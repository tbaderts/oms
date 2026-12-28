package org.omslab.core.service.lifecycle.tasks;

import org.omslab.common.model.Order;
import org.omslab.common.orchestration.Task;
import org.omslab.common.orchestration.TaskResult;
import org.omslab.core.model.OrderTaskContext;
import org.omslab.core.repository.OrderRepository;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

/**
 * Saves an existing order after a lifecycle change.
 *
 * <p>The order's version is set when its event is appended; a concurrent writer surfaces there, as
 * an {@code OptimisticLockingFailureException} from the appender (SPEC-0027). The orchestrator turns
 * it into a failed result carrying the exception, and the processor rethrows it so that the caller
 * retries (Kafka) or sees a 409 (REST) instead of a business refusal. Lifecycle commands also hold
 * the order's row lock, so such a conflict is rare here.
 */
@Component
@RequiredArgsConstructor
public class SaveOrderTask implements Task<OrderTaskContext> {

    private final OrderRepository orderRepository;

    @Override
    public TaskResult execute(OrderTaskContext context) {
        Order saved = orderRepository.saveAndFlush(context.getOrder());
        context.setOrder(saved);
        return TaskResult.success(getName(), "Order saved: " + saved.getOrderId());
    }
}
