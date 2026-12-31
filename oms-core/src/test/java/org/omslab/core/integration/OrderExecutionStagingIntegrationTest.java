package org.omslab.core.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.kafka.clients.consumer.Consumer;
import org.junit.jupiter.api.Test;
import org.omslab.common.model.Order;
import org.omslab.common.model.msg.OrderExecution;
import org.omslab.core.model.CommandLogEntry;
import org.omslab.core.model.CommandOutcome;
import org.omslab.core.model.OrderEvent;
import org.omslab.core.model.OutboxMessage;
import org.omslab.core.repository.CommandLogRepository;
import org.omslab.core.repository.OrderEventRepository;
import org.omslab.core.repository.OutboxRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.ConsumerFactory;

/**
 * SPEC-0191 AC-2: the OrderExecution is staged in the fill's transaction. When the fill rolls back after
 * the message was staged, nothing of either is left.
 */
class OrderExecutionStagingIntegrationTest extends AbstractSpiedWorldIntegrationTest {

    private static final String ORDER_EXECUTIONS = "oms_order_executions";

    @Autowired private OrderEventRepository orderEventRepository;
    @Autowired private CommandLogRepository commandLogRepository;
    @Autowired private OutboxRepository outboxRepository;
    @Autowired private ConsumerFactory<Object, Object> consumerFactory;

    @Test
    void failureAfterStaging_rollsBackTheFill() throws Exception {
        String orderId = createLiveOrder();
        String failed = orderId + "-FAIL";
        String applied = orderId + "-OK";
        Order before = orderRepository.findByOrderId(orderId).orElseThrow();
        AtomicInteger staged = new AtomicInteger();
        doAnswer(invocation -> {
            invocation.callRealMethod();
            staged.incrementAndGet();
            throw new IllegalStateException("broken after staging");
        }).when(stageOrderExecution).execute(argThat(context -> context != null && context.getExecution() != null
                && failed.equals(context.getExecution().getExecId())));

        List<String> published = new ArrayList<>();
        try (Consumer<Object, Object> consumer = TestConsumers.atEnd(consumerFactory, ORDER_EXECUTIONS)) {
            // SPEC-0134 AC-6: a failing task is a fault, not a refusal.
            assertEquals(500, postFill(failed, orderId, "10", null), "the fill fails with an internal error");

            assertEquals(1, staged.get(), "the message was staged before the failure");
            assertEquals(List.of(CommandOutcome.FAILED), fillOutcomes(orderId), "logged FAILED, not REFUSED");
            Order after = orderRepository.findByOrderId(orderId).orElseThrow();
            assertEquals(before.getState(), after.getState(), "state");
            assertEquals(0, before.getCumQty().compareTo(after.getCumQty()), "cumQty");
            assertEquals(before.getVersion(), after.getVersion(), "version");
            assertEquals(0, executionCount(orderId), "no executions row");
            assertEquals(List.of(1L, 2L), eventVersions(orderId), "NEW_ORDER and ACK only");
            assertTrue(outboxRepository.findAll().stream().noneMatch(row -> orderId.equals(row.getOrderId())
                    && row.getAggregateType() == OutboxMessage.AggregateType.PROJECTION), "no OrderExecution in the outbox");

            assertEquals(201, postFill(applied, orderId, "10", null), "the next fill applies");
            assertEquals(List.of(1L, 2L, 3L), eventVersions(orderId), "the failed fill left no event version");

            // The relay publishes one order's rows in the order they were staged, so a row the failed fill
            // had left in the outbox would arrive before the next fill's.
            TestConsumers.collect(consumer, r -> {
                if (r.value() instanceof OrderExecution oe && orderId.equals(oe.getOrderId())) {
                    published.add(oe.getExecId());
                }
            }, () -> published.contains(applied), "the OrderExecution of " + applied);
        }
        assertEquals(List.of(applied), published, "nothing is published for the failed fill");
    }

    private List<CommandOutcome> fillOutcomes(String orderId) {
        return commandLogRepository.findByOrderIdOrderByReceivedAtAscIdAsc(orderId).stream()
                .filter(entry -> "ExecutionCreateCmd".equals(entry.getType()))
                .map(CommandLogEntry::getOutcome)
                .toList();
    }

    private List<Long> eventVersions(String orderId) {
        return orderEventRepository.findByOrderIdOrderByVersionAsc(orderId).stream().map(OrderEvent::getVersion).toList();
    }
}
