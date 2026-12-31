package org.omslab.core.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.sql.SQLException;

import org.omslab.common.model.Order;
import org.omslab.common.model.State;
import org.omslab.core.mapper.AvroPayloadCodec;
import org.omslab.core.model.Event;
import org.omslab.core.model.OrderEvent;
import org.omslab.core.model.OrderEventSchemaVersion;
import org.omslab.core.model.OrderSnapshots;
import org.omslab.core.service.eventlog.OrderSnapshotCodec;
import org.omslab.core.repository.OrderEventRepository;
import org.omslab.core.repository.OrderRepository;
import org.omslab.core.repository.OutboxRepository;
import org.omslab.core.service.metrics.OrderFlowMetrics;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/**
 * SPEC-0027: the event version is the order's own version. The appender takes the next one from the
 * order, sets it on the order and finds a concurrent writer through the event log's unique version.
 */
@ExtendWith(MockitoExtension.class)
class OrderEventAppenderTest {

    @Mock private OrderEventRepository orderEventRepository;
    @Mock private OutboxRepository outboxRepository;

    private OrderEventAppender appender;

    @BeforeEach
    void setUp() {
        appender = new OrderEventAppender(
                orderEventRepository, outboxRepository, "oms_orders", "oms_executions", new AvroPayloadCodec(),
                new OrderFlowMetrics(new SimpleMeterRegistry(), mock(OrderRepository.class),
                        mock(org.omslab.core.service.leadership.Leadership.class), java.time.Clock.systemUTC(),
                        java.time.Duration.ofSeconds(15)),
                mock(org.omslab.core.repository.ExecutionRepository.class),
                new org.omslab.core.mapper.ExecutionMessageMapper(),
                mock(OutboxNudge.class),
                null,
                new OrderSnapshotCodec(),
                new OutboxTraceContext(io.micrometer.tracing.Tracer.NOOP));
    }

    /** The database gives the row its id: 900 + the version here. */
    private void storesEvents() {
        when(orderEventRepository.saveAndFlush(any())).thenAnswer(call -> {
            OrderEvent event = call.getArgument(0);
            org.springframework.test.util.ReflectionTestUtils.setField(event, "id", 900 + event.getVersion());
            return event;
        });
    }

    // AC-2
    @Test
    void appendsTheOrdersNextVersionWithoutQuerying() {
        storesEvents();
        Order order = order(4L);

        AppendedEvent appended = appender.appendOrderEvent(order, Event.ACK, null);

        assertEquals(new AppendedEvent(905L, 5L), appended, "the row's id and its version");
        assertEquals(5L, order.getVersion(), "the order carries the version of its latest event");
        ArgumentCaptor<OrderEvent> event = ArgumentCaptor.forClass(OrderEvent.class);
        verify(orderEventRepository).saveAndFlush(event.capture());
        assertEquals(5L, event.getValue().getVersion());
        assertEquals(5L, OrderSnapshots.decode(event.getValue()).getVersion(), "the snapshot is the order after the event");
        verifyNoMoreInteractions(orderEventRepository);
    }

    // AC-3
    @Test
    void versionConflictBecomesOptimisticLockingFailure() {
        when(orderEventRepository.saveAndFlush(any())).thenThrow(violation("uq_order_events_order_id_version"));

        OptimisticLockingFailureException conflict = assertThrows(
                OptimisticLockingFailureException.class, () -> appender.appendOrderEvent(order(2L), Event.ACK, null));

        assertEquals(true, conflict.getMessage().contains("ORD-1"), conflict.getMessage());
    }

    /**
     * SPEC-0046 AC-6: a commandId the order already applied, caught by the unique constraint when two
     * deliveries race past the dedup lookup, is the same typed refusal as one the lookup catches.
     */
    @Test
    void commandIdConstraintBecomesDuplicateCommand() {
        when(orderEventRepository.saveAndFlush(any())).thenThrow(violation("uq_order_events_order_id_command_id"));
        var command = new org.omslab.common.model.cmd.OrderCancelRequestCmd().type("OrderCancelRequestCmd").commandId("C-9").orderId("ORD-1");

        DuplicateCommandException duplicate = assertThrows(
                DuplicateCommandException.class, () -> appender.appendOrderEvent(order(2L), Event.CXL_REQUEST, command));

        assertEquals("ORD-1", duplicate.getOrderId());
        assertEquals("C-9", duplicate.getCommandId());
    }

    // Any other constraint keeps its own meaning.
    @Test
    void otherConstraintViolationsPropagate() {
        DataIntegrityViolationException other = violation("uq_some_other_constraint");
        when(orderEventRepository.saveAndFlush(any())).thenThrow(other);

        DataIntegrityViolationException thrown = assertThrows(
                DataIntegrityViolationException.class, () -> appender.appendOrderEvent(order(2L), Event.ACK, null));

        assertSame(other, thrown);
    }

    // SPEC-0024: every appended event records its schema version.
    @Test
    void appendsTheCurrentSchemaVersion() {
        storesEvents();
        appender.appendOrderEvent(order(4L), Event.ACK, null);

        ArgumentCaptor<OrderEvent> event = ArgumentCaptor.forClass(OrderEvent.class);
        verify(orderEventRepository).saveAndFlush(event.capture());
        assertEquals(
                OrderEventSchemaVersion.CURRENT, event.getValue().getSchemaVersion(),
                "the event records the schema version that wrote it");
    }

    /** SPEC-0022: every event names its tree, and an event a child's event caused names that event. */
    @Test
    void recordsTheTreeAndTheCausingChildEvent() {
        storesEvents();
        Order client = Order.builder().orderId("C-1").rootOrderId("C-1").state(State.LIVE).version(2L).build();

        appender.appendOrderEvent(client, Event.CHILD_CXL, null, new Cause("M-1", 4L));
        Order child = Order.builder().orderId("M-1").rootOrderId("C-1").parentOrderId("C-1").state(State.CXL).version(4L).build();
        appender.appendOrderEvent(child, Event.CXL, null);
        appender.appendOrderEvent(order(0L), Event.NEW_ORDER, null);

        ArgumentCaptor<OrderEvent> events = ArgumentCaptor.forClass(OrderEvent.class);
        verify(orderEventRepository, org.mockito.Mockito.times(3)).saveAndFlush(events.capture());
        OrderEvent onClient = events.getAllValues().get(0);
        assertEquals("C-1", onClient.getRootOrderId());
        assertEquals("M-1", onClient.getCausedByOrderId());
        assertEquals(4L, onClient.getCausedByOrderVersion());
        OrderEvent onChild = events.getAllValues().get(1);
        assertEquals("C-1", onChild.getRootOrderId(), "a market order's events belong to its client order's tree");
        assertEquals(null, onChild.getCausedByOrderId());
        assertEquals("ORD-1", events.getAllValues().get(2).getRootOrderId(), "an order without a root is its own");
    }

    private static Order order(long version) {
        return Order.builder().orderId("ORD-1").state(State.LIVE).version(version).build();
    }

    private static DataIntegrityViolationException violation(String constraint) {
        return new DataIntegrityViolationException(
                "could not execute statement",
                new ConstraintViolationException(
                        "duplicate key value violates unique constraint \"" + constraint + "\"",
                        new SQLException("duplicate key value violates unique constraint \"" + constraint + "\"", "23505"),
                        constraint));
    }
}
