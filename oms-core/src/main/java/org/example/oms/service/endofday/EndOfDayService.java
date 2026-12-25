package org.example.oms.service.endofday;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.example.common.model.State;
import org.example.common.model.cmd.OrderCloseCmd;
import org.example.oms.repository.OrderRepository;
import org.example.oms.service.calendar.TradingCalendar;
import org.example.oms.service.calendar.TradingCalendars;
import org.example.oms.service.command.CommandDispatch;
import org.example.oms.service.command.CommandDispatcher;
import org.example.oms.service.command.CommandOrigin;
import org.example.oms.service.command.KeyHeldException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.stereotype.Service;

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;

/**
 * End of day (SPEC-0029): expire the DAY orders still open, then close every order that is finished
 * — FILLED, CXL, REJ or EXP — so that nothing more happens to it.
 *
 * <p>An order is closed if its last event is before the cutoff, the instant end of day started,
 * or if this run expired it. An order that changed after the cutoff is left for the next end of day.
 * Each close is an {@code OrderCloseCmd} through the lifecycle pipeline, with a command id derived
 * from the order and the day.
 *
 * <p>One order's problem never stops the run: a refusal is logged, and any exception is logged with
 * the order id, counted in {@code oms.end-of-day.failures{step=close}} and left for the next end of
 * day. Applied closes are counted in {@code oms.end-of-day.orders{step=close}}. An order held behind a
 * dead-lettered command (SPEC-0149) is skipped and counted in {@code oms.end-of-day.skipped{step=close}}.
 *
 * <p>End of day runs per venue (SPEC-0104), at that venue's cutoff: it expires and closes only the
 * orders of that venue (see {@link VenueScope}), and its counters carry the venue.
 */
@Service
@Slf4j
public class EndOfDayService {

    static final String STEP = "close";
    /** Who the command log names as the sender of end-of-day closes (SPEC-0046). */
    static final String PRINCIPAL = "oms-core:end-of-day";
    private static final List<State> FINISHED = List.of(State.FILLED, State.CXL, State.REJ, State.EXP);
    private static final DateTimeFormatter DAY = DateTimeFormatter.BASIC_ISO_DATE.withZone(ZoneOffset.UTC);

    private final OrderRepository orderRepository;
    private final OrderExpiryService orderExpiryService;
    private final CommandDispatcher commandDispatcher;
    private final MeterRegistry meterRegistry;
    private final TradingCalendars calendars;

    @Autowired
    public EndOfDayService(OrderRepository orderRepository, OrderExpiryService orderExpiryService,
            CommandDispatcher commandDispatcher, MeterRegistry meterRegistry, TradingCalendars calendars) {
        this.orderRepository = orderRepository;
        this.orderExpiryService = orderExpiryService;
        this.commandDispatcher = commandDispatcher;
        this.meterRegistry = meterRegistry;
        this.calendars = calendars;
    }

    /** One venue, XNAS, trading every day at 17:00 New York: the OMS before SPEC-0104. */
    public EndOfDayService(OrderRepository orderRepository, OrderExpiryService orderExpiryService,
            CommandDispatcher commandDispatcher, MeterRegistry meterRegistry) {
        this(orderRepository, orderExpiryService, commandDispatcher, meterRegistry, OrderExpiryService.singleVenue());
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

    /** What one end of day did: orders expired, closed, and those that failed (either step). */
    public record EndOfDayResult(int expired, int closed, int failed) {}

    /** The default venue's end of day. */
    public EndOfDayResult run(Instant cutoff) {
        return run(calendars.defaultVenue().mic(), cutoff);
    }

    /** This venue's end of day at its cutoff: only the venue's orders are expired and closed (SPEC-0104). */
    public EndOfDayResult run(String venue, Instant cutoff) {
        VenueScope scope = VenueScope.of(calendars, venue);
        String mic = scope.venue();
        OrderExpiryService.Expiry expiry = orderExpiryService.expireAtEndOfDay(mic, cutoff);

        Set<String> toClose = new LinkedHashSet<>(scope.unchangedSince(orderRepository, FINISHED, cutoff));
        // An order the expiry poll expired a moment after the cutoff, before this run, is due by it too
        // (SPEC-0089 design D5): it closes tonight, not tomorrow.
        toClose.addAll(scope.expiredBy(orderRepository, cutoff));
        toClose.addAll(expiry.expired());

        int closed = 0;
        int failed = 0;
        for (String orderId : toClose) {
            OrderCloseCmd command = new OrderCloseCmd().orderId(orderId).text("End of day");
            command.setType("OrderCloseCmd");
            command.setCommandId("EOD-" + orderId + "-" + DAY.format(cutoff));
            try {
                var result = commandDispatcher.dispatch(command, CommandOrigin.scheduler(PRINCIPAL, cutoff));
                if (result instanceof CommandDispatch.Applied) {
                    closed++;
                    meterRegistry.counter("oms.end-of-day.orders", "step", STEP, "venue", mic).increment();
                } else {
                    log.debug("End-of-day close of order {} refused: {}", orderId, result.message());
                }
            } catch (KeyHeldException e) {
                // Not a failure: the order waits for an operator (SPEC-0149).
                meterRegistry.counter("oms.end-of-day.skipped", "step", STEP, "venue", mic).increment();
                log.info("End-of-day close of order {} skipped until the next end of day: held behind {}", orderId, e.getHeldBehind());
            } catch (ConcurrencyFailureException e) {
                failed++;
                meterRegistry.counter("oms.end-of-day.failures", "step", STEP, "venue", mic).increment();
                log.debug("End-of-day close of order {} lost to a concurrent command; next end of day", orderId);
            } catch (RuntimeException e) {
                failed++;
                meterRegistry.counter("oms.end-of-day.failures", "step", STEP, "venue", mic).increment();
                log.debug("End-of-day close of order {} failed; next end of day: {}", orderId, e.toString());
            }
        }
        int expired = expiry.expired().size();
        int allFailed = expiry.failed() + failed;
        log.info("End of day of {} at {}: {} order(s) expired, {} closed, {} failed", mic, cutoff, expired, closed, allFailed);
        return new EndOfDayResult(expired, closed, allFailed);
    }
}
