package org.example.oms.service.command.tasks;

import java.util.function.Predicate;

import org.example.common.model.Order;
import org.example.common.orchestration.ConditionalTask;
import org.example.common.orchestration.TaskResult;
import org.example.oms.model.OrderTaskContext;
import org.example.oms.repository.OrderRepository;
import org.example.oms.service.ConstraintViolations;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * Task that persists the order to the database. Only executes if validation has passed and the
 * order is in a valid state.
 */
@Component
@Slf4j
public class PersistOrderTask implements ConditionalTask<OrderTaskContext> {

    /** The unique constraint that makes a create idempotent (changelog 002). */
    public static final String SESSION_CL_ORD_ID_CONSTRAINT = "uq_orders_session_cl_ord_id";

    private final OrderRepository orderRepository;

    public PersistOrderTask(OrderRepository orderRepository) {
        this.orderRepository = orderRepository;
    }

    @Override
    public TaskResult execute(OrderTaskContext context) {
        Order order = context.getOrder();

        // The exists check is a fast path only — it races. The unique constraint on
        // (session_id, cl_ord_id) is what actually enforces idempotence, and saveAndFlush below
        // makes the resulting violation surface here rather than at commit time, where it would
        // escape the processor entirely and be reported to the client as a 500.
        if (orderRepository.existsBySessionIdAndClOrdId(order.getSessionId(), order.getClOrdId())) {
            log.debug("Idempotence check failed: {}", duplicate(order));
            return refuseDuplicate(context, order);
        }

        Order savedOrder;
        try {
            savedOrder = orderRepository.saveAndFlush(order);
        } catch (DataIntegrityViolationException e) {
            // Only the unique (session_id, cl_ord_id) means a duplicate. Any other violation is a
            // fault of the insert: it leaves the task as it is, for the orchestrator to log and
            // the processor to throw on (SPEC-0134).
            if (!ConstraintViolations.names(e, SESSION_CL_ORD_ID_CONSTRAINT)) {
                throw e;
            }
            log.debug("Idempotence constraint violation: {}", duplicate(order));
            return refuseDuplicate(context, order);
        }

        // Update context with persisted order (now has database ID)
        context.setOrder(savedOrder);

        log.debug(
                "Order persisted with ID: {}, orderId: {}, symbol: {}",
                savedOrder.getId(),
                savedOrder.getOrderId(),
                savedOrder.getSymbol());

        // Store database ID in context
        context.put("databaseId", savedOrder.getId());

        return TaskResult.success(getName(), "Order persisted with ID: " + savedOrder.getId());
    }

    private TaskResult refuseDuplicate(OrderTaskContext context, Order order) {
        String message = duplicate(order);
        context.markValidationFailed(message);
        return TaskResult.failed(getName(), message);
    }

    private static String duplicate(Order order) {
        return "Duplicate order for sessionId=" + order.getSessionId() + " and clOrdId=" + order.getClOrdId();
    }

    @Override
    public Predicate<OrderTaskContext> getPrecondition() {
        // Only persist if validation passed and order is valid
        return OrderTaskContext::isValid;
    }

    @Override
    public String getSkipReason(OrderTaskContext context) {
        return "Order validation failed, skipping persistence: " + context.getErrorMessage();
    }
}
