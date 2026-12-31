package org.omslab.core.service.execution.tasks;

import java.time.Instant;

import org.omslab.common.model.Order;
import org.omslab.common.orchestration.Task;
import org.omslab.common.orchestration.TaskExecutionException;
import org.omslab.common.orchestration.TaskResult;
import org.omslab.core.mapper.OrderExecutionMessageMapper;
import org.omslab.core.model.OrderTaskContext;
import org.omslab.core.service.AppendedEvent;
import org.omslab.core.service.OrderEventAppender;
import org.omslab.core.service.StagedMessage;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Stages the {@code OrderExecution} of a fill, bust, whack or correction: the execution together with
 * its order as of that change, so that a downstream system such as booking need not query the order
 * (SPEC-0020). It is only published; no table holds it (SPEC-0191).
 *
 * <p>Runs after {@link PublishExecutionEventTask} or {@link RecordExecutionLifecycleTask}: that is where
 * the event the message names is recorded, and staging after it keeps the outbox order the
 * consumers rely on (the order message, the execution message, then this one). A failure fails the
 * task, so the whole command rolls back rather than leaving a fill that is not published.
 */
@Component
public class StageOrderExecutionTask implements Task<OrderTaskContext> {

    private final OrderExecutionMessageMapper mapper;
    private final OrderEventAppender orderEventAppender;
    private final String topic;

    public StageOrderExecutionTask(
            OrderExecutionMessageMapper mapper,
            OrderEventAppender orderEventAppender,
            @Value("${kafka.order-execution-topic:oms_order_executions}") String topic) {
        this.mapper = mapper;
        this.orderEventAppender = orderEventAppender;
        this.topic = topic;
    }

    @Override
    public TaskResult execute(OrderTaskContext context) throws TaskExecutionException {
        Order order = context.getOrder();
        AppendedEvent event = context.<AppendedEvent>get(AppendedEvent.KEY).orElseThrow(() -> new TaskExecutionException(
                getName(), "No event in context for orderId=" + order.getOrderId()));

        // Staging encodes the message, so it can fail on a value the schema cannot carry.
        orderEventAppender.stageMessage(new StagedMessage(
                topic,
                OrderEventAppender.partitionKey(order),
                order.getOrderId(),
                event.eventId(),
                event.orderVersion(),
                mapper.toOrderExecutionMessage(context.getExecution(), order, event, Instant.now())));

        return TaskResult.success(
                getName(), String.format("OrderExecution staged for orderId=%s v%d", order.getOrderId(), event.orderVersion()));
    }
}
