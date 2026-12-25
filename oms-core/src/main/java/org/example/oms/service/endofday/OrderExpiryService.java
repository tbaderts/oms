package org.example.oms.service.endofday;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

import org.example.common.model.State;
import org.example.common.model.TimeInForce;
import org.example.common.model.cmd.OrderExpireCmd;
import org.example.oms.repository.OrderRepository;
import org.example.oms.service.calendar.TradingCalendar;
import org.example.oms.service.calendar.TradingCalendars;
import org.example.oms.service.calendar.VenueResolver;
import org.example.oms.service.command.CommandDispatch;
import org.example.oms.service.command.CommandDispatcher;
import org.example.oms.service.command.CommandOrigin;
import org.example.oms.service.command.KeyHeldException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.stereotype.Service;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;

/**
 * Expires orders whose time in force has run out (SPEC-0029, SPEC-0089): every open order whose
 * {@code expireTime} — computed from its time in force when it was created — has passed, by the
 * expiry poll or at end of day.
 *
 * <p>Each order is expired with an {@code OrderExpireCmd} through the lifecycle pipeline, in its own
 * transaction, exactly as a venue's expiry would be: an {@code EXP} event and a published order. The
 * command id is derived from the order and the day, so a repeated run is refused as a duplicate.
 *
 * <p>One order's problem never stops the others: a refusal is logged, and any exception — a
 * concurrent command, a database error — is logged with the order id, counted in
 * {@code oms.end-of-day.failures{step=expire}}, and retried by the next run. Applied expiries are
 * counted in {@code oms.end-of-day.orders{step=expire}}. An order held behind a dead-lettered command
 * (SPEC-0149) is skipped until the next run and counted in {@code oms.end-of-day.skipped{step=expire}}. The
 * counters carry the order's venue
 * (SPEC-0104): at end of day the run's venue, in the poll the venue the order names.
 *
 * <p>End of day expires one venue's orders at a time (SPEC-0104); the poll expires every order whose
 * own expireTime, already that of its venue's session end, has passed.
 */
@Service
@Slf4j
public class OrderExpiryService {

    static final String STEP = "expire";
    /** Who the command log names as the sender of expiries (SPEC-0046). */
    static final String PRINCIPAL = "oms-core:expiry";
    private static final List<State> OPEN = List.of(State.LIVE, State.UNACK);
    private static final DateTimeFormatter DAY = DateTimeFormatter.BASIC_ISO_DATE.withZone(ZoneOffset.UTC);

    private final OrderRepository orderRepository;
    private final CommandDispatcher commandDispatcher;
    private final MeterRegistry meterRegistry;
    private final TradingCalendars calendars;
    private final VenueResolver venueResolver;

    @Autowired
    public OrderExpiryService(OrderRepository orderRepository, CommandDispatcher commandDispatcher,
            MeterRegistry meterRegistry, TradingCalendars calendars, VenueResolver venueResolver) {
        this.orderRepository = orderRepository;
        this.commandDispatcher = commandDispatcher;
        this.meterRegistry = meterRegistry;
        this.calendars = calendars;
        this.venueResolver = venueResolver;
    }

    /** One venue, XNAS, trading every day at 17:00 New York: the OMS before SPEC-0104. */
    public OrderExpiryService(OrderRepository orderRepository, CommandDispatcher commandDispatcher, MeterRegistry meterRegistry) {
        this(orderRepository, commandDispatcher, meterRegistry, singleVenue());
    }

    private OrderExpiryService(OrderRepository orderRepository, CommandDispatcher commandDispatcher,
            MeterRegistry meterRegistry, TradingCalendars calendars) {
        this(orderRepository, commandDispatcher, meterRegistry, calendars, new VenueResolver(calendars, new SimpleMeterRegistry()));
    }

    /** The single every-day venue of the convenience constructors. */
    static TradingCalendars singleVenue() {
        return TradingCalendars.everyDay("XNAS", LocalTime.of(17, 0), ZoneId.of("America/New_York"));
    }

    /**
     * Registers this step's counters at 0 for every venue, so their series exist before the first run
     * (SPEC-0038).
     */
    @PostConstruct
    void registerMeters() {
        for (TradingCalendar venue : calendars.all()) {
            meterRegistry.counter("oms.end-of-day.orders", "step", STEP, "venue", venue.mic());
            meterRegistry.counter("oms.end-of-day.failures", "step", STEP, "venue", venue.mic());
            meterRegistry.counter("oms.end-of-day.skipped", "step", STEP, "venue", venue.mic());
        }
    }

    /** The orders one expiry pass expired, and how many it could not. */
    public record Expiry(List<String> expired, int failed) {}

    /** Which run expires an order: the text says it (SPEC-0093 AC-9). */
    private enum Mode { POLL, END_OF_DAY }

    /** Expires the open orders due by {@code now}, of every venue; the expiry poll. */
    public int expireDue(Instant now) {
        return expire(orderRepository.findDue(OPEN, now), now, Mode.POLL, null).expired().size();
    }

    /** Expires the default venue's open orders due by the cutoff; its end of day. */
    public Expiry expireAtEndOfDay(Instant cutoff) {
        return expireAtEndOfDay(calendars.defaultVenue().mic(), cutoff);
    }

    /** Expires this venue's open orders due by the cutoff; its end of day (SPEC-0104). */
    public Expiry expireAtEndOfDay(String venue, Instant cutoff) {
        VenueScope scope = VenueScope.of(calendars, venue);
        return expire(scope.due(orderRepository, OPEN, cutoff), cutoff, Mode.END_OF_DAY, scope.venue());
    }

    /**
     * Why this order expires (SPEC-0093 AC-1, AC-5, AC-9). GTC first: it is withdrawn, whatever its
     * expire time. An order without a time in force is a DAY order (the FIX default).
     */
    static String reason(OrderRepository.DueOrder order, Mode mode) {
        if (order.timeInForce() == TimeInForce.GOOD_TILL_CANCEL) {
            return "GOOD_TILL_CANCEL order expired: time in force no longer supported";
        }
        String tif = order.timeInForce() != null ? order.timeInForce().name() : TimeInForce.DAY.name();
        if (order.expireTime() == null) {
            return tif + " order expired: no expire time";
        }
        return mode == Mode.END_OF_DAY
                ? tif + " order expired at end of day"
                : tif + " order expired: expire time " + order.expireTime() + " reached";
    }

    /** {@code venue} tags the counters; null: the venue each order names (the poll). */
    private Expiry expire(List<OrderRepository.DueOrder> due, Instant now, Mode mode, String venue) {
        List<String> expired = new ArrayList<>();
        int failed = 0;
        for (OrderRepository.DueOrder order : due) {
            String orderId = order.orderId();
            String tag = venue != null ? venue : venueResolver.venueOf(order.exDestination(), order.securityExchange());
            OrderExpireCmd command = new OrderExpireCmd().orderId(orderId).text(reason(order, mode));
            command.setType("OrderExpireCmd");
            command.setCommandId("EXP-" + orderId + "-" + DAY.format(now));
            try {
                var result = commandDispatcher.dispatch(command, CommandOrigin.scheduler(PRINCIPAL, now));
                if (result instanceof CommandDispatch.Applied) {
                    expired.add(orderId);
                    meterRegistry.counter("oms.end-of-day.orders", "step", STEP, "venue", tag).increment();
                } else {
                    log.debug("Expiry of order {} refused: {}", orderId, result.message());
                }
            } catch (KeyHeldException e) {
                // Not a failure: the order waits for an operator (SPEC-0149).
                meterRegistry.counter("oms.end-of-day.skipped", "step", STEP, "venue", tag).increment();
                log.info("Expiry of order {} skipped until the next run: held behind {}", orderId, e.getHeldBehind());
            } catch (ConcurrencyFailureException e) {
                failed++;
                meterRegistry.counter("oms.end-of-day.failures", "step", STEP, "venue", tag).increment();
                log.debug("Expiry of order {} lost to a concurrent command; retried on the next run", orderId);
            } catch (RuntimeException e) {
                failed++;
                meterRegistry.counter("oms.end-of-day.failures", "step", STEP, "venue", tag).increment();
                log.debug("Expiry of order {} failed; retried on the next run: {}", orderId, e.toString());
            }
        }
        if (!due.isEmpty()) {
            log.info("Expired {} of {} order(s), {} failed ({}{})", expired.size(), due.size(), failed, mode,
                    venue != null ? " " + venue : "");
        }
        return new Expiry(expired, failed);
    }
}
