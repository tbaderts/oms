package org.example.oms.service.metrics;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.Map;

import org.example.common.model.Side;
import org.example.common.model.State;
import org.example.oms.model.Event;
import org.example.oms.repository.OrderRepository;
import org.example.oms.service.leadership.Leadership;
import org.example.oms.service.leadership.Role;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;

/**
 * What the OMS does with orders, as metrics (SPEC-0038): the order events appended, the orders in
 * each state, and the quantity filled.
 *
 * <p>Events and fills are recorded after the transaction that appended them commits. A change rolled
 * back later in its pipeline, or by a concurrent writer, never shows. Every series is registered at
 * startup with 0, so dashboards and {@code rate()} have data from the first export; the label sets
 * are the enum values and stay small.
 *
 * <p>Orders by state (SPEC-0139) are read in one grouped query, at most once per {@code refresh} (by
 * default the export interval), and only by the instance that held the scheduler leadership at its
 * last scheduled check ({@link Leadership#heldAtLastCheck}: a gauge read takes no role and does no
 * I/O). The
 * other instances report no value ({@code NaN}); the dashboards take {@code max by (state)}, which
 * skips it. A failed query also reports no value, logged at WARN.
 */
@Slf4j
@Component
public class OrderFlowMetrics {

    /** Order events appended to {@code order_events}, by {@link Event}. */
    public static final String ORDER_EVENTS = "oms.order.events";

    /** Orders currently in each {@link State}, read from {@code orders}. */
    public static final String ORDERS_BY_STATE = "oms.orders.by_state";

    /** Quantity of each fill, by the order's {@link Side}: count is fills, total is quantity. */
    public static final String EXECUTION_QUANTITY = "oms.executions.quantity";

    private final Map<Event, Counter> events = new EnumMap<>(Event.class);
    private final Map<Side, DistributionSummary> fills = new EnumMap<>(Side.class);

    private final OrderRepository orderRepository;
    private final Leadership leadership;
    private final Clock clock;
    private final Duration refresh;

    /** The last counts read, and when; null until the first read. Guarded by {@code this}. */
    private Map<State, Long> counts;
    private Instant readAt;

    public OrderFlowMetrics(MeterRegistry meterRegistry, OrderRepository orderRepository, Leadership leadership,
            Clock clock,
            @Value("${oms.metrics.orders-by-state.refresh:${management.otlp.metrics.export.step:15s}}") Duration refresh) {
        this.orderRepository = orderRepository;
        this.leadership = leadership;
        this.clock = clock;
        this.refresh = refresh;
        for (Event event : Event.values()) {
            events.put(event, Counter.builder(ORDER_EVENTS)
                    .description("Order events appended to the event log")
                    .tag("event", event.name())
                    .register(meterRegistry));
        }
        for (Side side : Side.values()) {
            fills.put(side, DistributionSummary.builder(EXECUTION_QUANTITY)
                    .description("Quantity of each fill")
                    .baseUnit("shares")
                    .tag("side", side.name())
                    .register(meterRegistry));
        }
        for (State state : State.values()) {
            Gauge.builder(ORDERS_BY_STATE, this, metrics -> metrics.ordersIn(state))
                    .description("Orders currently in this state, reported by the scheduler leader")
                    .tag("state", state.name())
                    .strongReference(true)
                    .register(meterRegistry);
        }
    }

    /** Orders in {@code state}: from the cached grouped count, NaN on an instance that is not the scheduler leader. */
    double ordersIn(State state) {
        Map<State, Long> snapshot = snapshot();
        return snapshot == null ? Double.NaN : snapshot.get(state);
    }

    private synchronized Map<State, Long> snapshot() {
        Instant now = clock.instant();
        if (readAt != null && now.isBefore(readAt.plus(refresh))) {
            return counts;
        }
        readAt = now;
        // Not holds(): a metric must neither take the role nor do I/O. The scheduled jobs' own
        // checks keep this view current.
        if (!leadership.heldAtLastCheck(Role.SCHEDULER)) {
            counts = null;
            return null;
        }
        try {
            Map<State, Long> read = new EnumMap<>(State.class);
            for (State state : State.values()) {
                read.put(state, 0L);
            }
            orderRepository.countGroupedByState().forEach(row -> read.put(row.getState(), row.getOrders()));
            counts = read;
        } catch (RuntimeException e) {
            log.warn("Orders by state could not be read; reporting no value until the next refresh in {}", refresh, e);
            counts = null;
        }
        return counts;
    }

    /** Counts one appended order event, once its transaction commits. */
    public void recordEvent(Event event) {
        afterCommit(() -> events.get(event).increment());
    }

    /** Records one fill of {@code quantity} for an order on {@code side}, once its transaction commits. */
    public void recordFill(Side side, BigDecimal quantity) {
        if (side == null || quantity == null) {
            return;
        }
        afterCommit(() -> fills.get(side).record(quantity.doubleValue()));
    }

    private static void afterCommit(Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                action.run();
            }
        });
    }
}
