package org.example.oms.service.endofday;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

import org.example.common.model.State;
import org.example.common.model.TimeInForce;
import org.example.common.model.cmd.OrderExpireCmd;
import org.example.oms.repository.OrderRepository;
import org.example.oms.service.command.CommandDispatch;
import org.example.oms.service.command.CommandDispatcher;
import org.example.oms.service.command.CommandOrigin;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.stereotype.Service;

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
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
 * counted in {@code oms.end-of-day.orders{step=expire}}.
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class OrderExpiryService {

    static final String STEP = "expire";
    /** Who the command log names as the sender of expiries (SPEC-0046). */
    static final String PRINCIPAL = "oms-core:expiry";
    private static final List<State> OPEN = List.of(State.LIVE, State.UNACK);
    private static final DateTimeFormatter DAY = DateTimeFormatter.BASIC_ISO_DATE.withZone(ZoneOffset.UTC);

    private final OrderRepository orderRepository;
    private final CommandDispatcher commandDispatcher;
    private final MeterRegistry meterRegistry;

    /** Registers this step's counters at 0, so their series exist before the first run (SPEC-0038). */
    @PostConstruct
    void registerMeters() {
        meterRegistry.counter("oms.end-of-day.orders", "step", STEP);
        meterRegistry.counter("oms.end-of-day.failures", "step", STEP);
    }

    /** The orders one expiry pass expired, and how many it could not. */
    public record Expiry(List<String> expired, int failed) {}

    /** Which run expires an order: the text says it (SPEC-0093 AC-9). */
    private enum Mode { POLL, END_OF_DAY }

    /** Expires the open orders due by {@code now}; the expiry poll. */
    public int expireDue(Instant now) {
        return expire(orderRepository.findDue(OPEN, now), now, Mode.POLL).expired().size();
    }

    /** Expires the open orders due by the cutoff; end of day. */
    public Expiry expireAtEndOfDay(Instant cutoff) {
        return expire(orderRepository.findDue(OPEN, cutoff), cutoff, Mode.END_OF_DAY);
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

    private Expiry expire(List<OrderRepository.DueOrder> due, Instant now, Mode mode) {
        List<String> expired = new ArrayList<>();
        int failed = 0;
        for (OrderRepository.DueOrder order : due) {
            String orderId = order.orderId();
            OrderExpireCmd command = new OrderExpireCmd().orderId(orderId).text(reason(order, mode));
            command.setType("OrderExpireCmd");
            command.setCommandId("EXP-" + orderId + "-" + DAY.format(now));
            try {
                var result = commandDispatcher.dispatch(command, CommandOrigin.scheduler(PRINCIPAL, now));
                if (result instanceof CommandDispatch.Applied) {
                    expired.add(orderId);
                    meterRegistry.counter("oms.end-of-day.orders", "step", STEP).increment();
                } else {
                    log.warn("Expiry of order {} refused: {}", orderId, result.message());
                }
            } catch (ConcurrencyFailureException e) {
                failed++;
                meterRegistry.counter("oms.end-of-day.failures", "step", STEP).increment();
                log.warn("Expiry of order {} lost to a concurrent command; retried on the next run", orderId);
            } catch (RuntimeException e) {
                failed++;
                meterRegistry.counter("oms.end-of-day.failures", "step", STEP).increment();
                log.error("Expiry of order {} failed; retried on the next run", orderId, e);
            }
        }
        if (!due.isEmpty()) {
            log.info("Expired {} of {} order(s), {} failed ({})", expired.size(), due.size(), failed, mode);
        }
        return new Expiry(expired, failed);
    }
}
