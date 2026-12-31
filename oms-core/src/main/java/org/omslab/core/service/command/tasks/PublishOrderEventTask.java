package org.omslab.core.service.command.tasks;

import java.util.function.Predicate;

import org.omslab.common.model.Order;
import org.omslab.common.orchestration.ConditionalTask;
import org.omslab.common.orchestration.TaskResult;
import org.omslab.core.model.Event;
import org.omslab.core.model.OrderTaskContext;
import org.omslab.core.service.AppendedEvent;
import org.omslab.core.service.OrderEventAppender;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Records the order-created event and stages the new order for publication.
 *
 * <p>Only executes if the order has been successfully persisted (has a database ID).
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class PublishOrderEventTask implements ConditionalTask<OrderTaskContext> {

    private final OrderEventAppender orderEventAppender;

    @Override
    public TaskResult execute(OrderTaskContext context) {
        Order order = context.getOrder();

        // The create pipeline never sets an event; every other pipeline that reuses this task
        // names the change it made.
        Event event = context.getEvent() != null ? context.getEvent() : Event.NEW_ORDER;

        AppendedEvent appended = orderEventAppender.appendOrderEvent(order, event, context.getCommand());

        context.put(AppendedEvent.KEY, appended);

        log.debug("Recorded {} v{} for order {}", event, appended.orderVersion(), order.getOrderId());

        return TaskResult.success(
                getName(), "Event recorded for order: " + order.getOrderId());
    }

    @Override
    public Predicate<OrderTaskContext> getPrecondition() {
        // Only publish if order has been persisted (has database ID)
        return ctx -> ctx.getOrder() != null && ctx.getOrder().getId() != null;
    }

    @Override
    public String getSkipReason(OrderTaskContext context) {
        return "Order not yet persisted, skipping event publication";
    }
}
