package org.example.oms.service.metrics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import org.example.common.model.Side;
import org.example.common.model.State;
import org.example.oms.model.Event;
import org.example.oms.repository.OrderRepository;
import org.example.oms.service.leadership.Leadership;
import org.example.oms.service.leadership.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/**
 * The order-flow meters count only what was committed (SPEC-0038): a change rolled back after the
 * event was appended must not show in the numbers.
 */
class OrderFlowMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final OrderRepository orderRepository = mock(OrderRepository.class);
    private final Leadership leadership = mock(Leadership.class);
    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-17T10:00:00Z"));
    private final OrderFlowMetrics metrics =
            new OrderFlowMetrics(registry, orderRepository, leadership, clock, Duration.ofSeconds(15));

    @AfterEach
    void clearSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void recordsAfterCommitOnly() {
        TransactionSynchronizationManager.initSynchronization();
        metrics.recordEvent(Event.FILL);
        metrics.recordFill(Side.BUY, new BigDecimal("25"));

        assertEquals(0, events(Event.FILL), "nothing before commit");
        assertEquals(0, fills(Side.BUY));

        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);

        assertEquals(1, events(Event.FILL));
        assertEquals(1, fills(Side.BUY));
        assertEquals(25.0, registry.get(OrderFlowMetrics.EXECUTION_QUANTITY).tag("side", "BUY").summary().totalAmount());
    }

    /** SPEC-0044: busts, corrections and whacks are counted like every other event, after commit. */
    @Test
    void executionLifecycleEventsAreCountedAfterCommit() {
        TransactionSynchronizationManager.initSynchronization();
        metrics.recordEvent(Event.EXEC_BUST);
        metrics.recordEvent(Event.EXEC_CORRECT);
        metrics.recordEvent(Event.EXEC_WHACK);

        assertEquals(0, events(Event.EXEC_BUST), "nothing before commit");

        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);

        assertEquals(1, events(Event.EXEC_BUST));
        assertEquals(1, events(Event.EXEC_CORRECT));
        assertEquals(1, events(Event.EXEC_WHACK));
    }

    @Test
    void recordsNothingOnRollback() {
        TransactionSynchronizationManager.initSynchronization();
        metrics.recordEvent(Event.ACK);
        metrics.recordFill(Side.SELL, BigDecimal.TEN);

        TransactionSynchronizationManager.getSynchronizations()
                .forEach(s -> s.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));

        assertEquals(0, events(Event.ACK));
        assertEquals(0, fills(Side.SELL));
    }

    @Test
    void recordsImmediatelyWithoutATransaction() {
        metrics.recordEvent(Event.NEW_ORDER);
        metrics.recordFill(Side.SELL, new BigDecimal("3.5"));

        assertEquals(1, events(Event.NEW_ORDER));
        assertEquals(1, fills(Side.SELL));
    }

    @Test
    void everySeriesExistsFromTheStart() {
        for (Event event : Event.values()) {
            assertEquals(0, events(event), event.name());
        }
        for (Side side : Side.values()) {
            assertEquals(0, fills(side), side.name());
        }
        for (State state : State.values()) {
            assertNotNull(registry.find(OrderFlowMetrics.ORDERS_BY_STATE).tag("state", state.name()).gauge(), state.name());
        }
    }

    /** SPEC-0139 AC-7: the scheduler leader reads the counts. */
    @Test
    void leaderReportsTheCounts() {
        when(leadership.heldAtLastCheck(Role.SCHEDULER)).thenReturn(true);
        when(orderRepository.countGroupedByState()).thenReturn(List.of(count(State.LIVE, 7), count(State.FILLED, 2)));

        assertEquals(7.0, byState(State.LIVE));
        assertEquals(2.0, byState(State.FILLED));
    }

    /** SPEC-0139 AC-6: a state with no orders is absent from the grouped result and reads 0. */
    @Test
    void missingStatesReadZero() {
        when(leadership.heldAtLastCheck(Role.SCHEDULER)).thenReturn(true);
        when(orderRepository.countGroupedByState()).thenReturn(List.of(count(State.LIVE, 7)));

        assertEquals(0.0, byState(State.NEW));
        assertEquals(0.0, byState(State.CXL));
    }

    /**
     * SPEC-0139 AC-6: reading all eight gauges, twice, within the refresh interval runs one grouped
     * query; after the interval the next read runs it again. The per-state count is never used.
     */
    @Test
    void ordersByStateRunsOneGroupedQueryPerInterval() {
        when(leadership.heldAtLastCheck(Role.SCHEDULER)).thenReturn(true);
        when(orderRepository.countGroupedByState()).thenReturn(List.of(count(State.LIVE, 7)));

        for (int read = 0; read < 2; read++) {
            for (State state : State.values()) {
                byState(state);
            }
        }
        clock.advance(Duration.ofSeconds(14));
        byState(State.LIVE);
        verify(orderRepository, times(1)).countGroupedByState();

        clock.advance(Duration.ofSeconds(1));
        byState(State.LIVE);
        verify(orderRepository, times(2)).countGroupedByState();
        verify(orderRepository, never()).countByState(any());
    }

    /** SPEC-0139 AC-7: an instance without the scheduler leadership runs no query and reports no value. */
    @Test
    void nonLeaderRunsNoQueryAndReportsNoValue() {
        when(leadership.heldAtLastCheck(Role.SCHEDULER)).thenReturn(false);

        for (State state : State.values()) {
            assertEquals(Double.NaN, byState(state), state.name());
        }
        verify(orderRepository, never()).countGroupedByState();
        verify(orderRepository, never()).countByState(any());
    }

    /**
     * SPEC-0139 review: a gauge read never takes a role or checks the session. Only the cheap view of
     * the last scheduled check is read, and only once per refresh.
     */
    @Test
    void gaugeNeverTakesLeadership() {
        when(leadership.heldAtLastCheck(Role.SCHEDULER)).thenReturn(true);
        when(orderRepository.countGroupedByState()).thenReturn(List.of(count(State.LIVE, 7)));

        for (int read = 0; read < 3; read++) {
            for (State state : State.values()) {
                byState(state);
            }
        }
        verify(leadership, never()).holds(any());
        verify(leadership, never()).held();
        verify(leadership, times(1)).heldAtLastCheck(Role.SCHEDULER);
    }

    /** SPEC-0139 review: leadership lost drops the cached counts; regained, the next refresh queries again. */
    @Test
    void lostLeadershipDropsTheCache() {
        when(leadership.heldAtLastCheck(Role.SCHEDULER)).thenReturn(true, false, true);
        when(orderRepository.countGroupedByState()).thenReturn(List.of(count(State.LIVE, 7)), List.of(count(State.LIVE, 9)));

        assertEquals(7.0, byState(State.LIVE));
        clock.advance(Duration.ofSeconds(15));
        assertEquals(Double.NaN, byState(State.LIVE), "lost: no value, not the old count");
        clock.advance(Duration.ofSeconds(15));
        assertEquals(9.0, byState(State.LIVE), "regained: read again");
        verify(orderRepository, times(2)).countGroupedByState();
    }

    /** A failed query reports no value rather than throwing into the exporter. */
    @Test
    void failedQueryReportsNoValue() {
        when(leadership.heldAtLastCheck(Role.SCHEDULER)).thenReturn(true);
        when(orderRepository.countGroupedByState()).thenThrow(new IllegalStateException("database down"));

        assertEquals(Double.NaN, byState(State.LIVE));
    }

    private double byState(State state) {
        return registry.get(OrderFlowMetrics.ORDERS_BY_STATE).tag("state", state.name()).gauge().value();
    }

    private static OrderRepository.StateCount count(State state, long orders) {
        return new OrderRepository.StateCount() {
            @Override
            public State getState() {
                return state;
            }

            @Override
            public long getOrders() {
                return orders;
            }
        };
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration by) {
            now = now.plus(by);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private double events(Event event) {
        return registry.get(OrderFlowMetrics.ORDER_EVENTS).tag("event", event.name()).counter().count();
    }

    private long fills(Side side) {
        return registry.get(OrderFlowMetrics.EXECUTION_QUANTITY).tag("side", side.name()).summary().count();
    }
}
