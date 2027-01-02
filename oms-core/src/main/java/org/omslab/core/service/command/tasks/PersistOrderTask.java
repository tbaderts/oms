package org.omslab.core.service.command.tasks;

import java.util.function.Predicate;

import org.omslab.common.model.Order;
import org.omslab.common.orchestration.ConditionalTask;
import org.omslab.common.orchestration.TaskResult;
import org.omslab.core.model.OrderTaskContext;
import org.omslab.core.repository.OrderRepository;
import org.omslab.core.service.ConstraintViolations;
import org.omslab.core.service.command.UsedOrderIds;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Task that persists the order to the database. Only executes if validation has passed and the
 * order is in a valid state.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class PersistOrderTask implements ConditionalTask<OrderTaskContext> {

    /** The unique constraint that makes a create idempotent (changelog 002). */
    public static final String SESSION_CL_ORD_ID_CONSTRAINT = "uq_orders_session_cl_ord_id";

    /** The unique index that lets one order have an id (changelog 040). */
    public static final String ORDER_ID_CONSTRAINT = "uq_orders_order_id";

    private final OrderRepository orderRepository;
    private final UsedOrderIds usedOrderIds;

    @Override
    public TaskResult execute(OrderTaskContext context) {
        Order order = context.getOrder();

        // The exists check is a fast path only — it races. The unique constraint on
        // (session_id, cl_ord_id) is what actually enforces idempotence, and saveAndFlush below
        // makes the resulting violation surface here rather than at commit time, where it would
        // escape the processor entirely and be reported to the client as a 500.
        if (orderRepository.existsBySessionIdAndClOrdId(order.getSessionId(), order.getClOrdId())) {
            log.debug("Idempotence check failed: {}", duplicate(order));
            return refuse(context, duplicate(order));
        }

        // An id that the sender chose may belong to an order already, or to an archived one, which only
        // this check finds (SPEC-0204). An id generated in this run is new.
        if (context.getGeneratedOrderId() == null && usedOrderIds.isUsed(order.getOrderId())) {
            return refuse(context, usedOrderId(order));
        }

        Order savedOrder;
        try {
            savedOrder = orderRepository.saveAndFlush(order);
        } catch (DataIntegrityViolationException e) {
            // A concurrent create with the same ids got there first. Any other violation is a
            // fault of the insert: it leaves the task as it is, for the orchestrator to log and
            // the processor to throw on (SPEC-0134).
            if (ConstraintViolations.names(e, SESSION_CL_ORD_ID_CONSTRAINT)) {
                log.debug("Idempotence constraint violation: {}", duplicate(order));
                return refuse(context, duplicate(order));
            }
            if (ConstraintViolations.names(e, ORDER_ID_CONSTRAINT)) {
                return refuse(context, usedOrderId(order));
            }
            throw e;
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

    private TaskResult refuse(OrderTaskContext context, String message) {
        context.markValidationFailed(message);
        return TaskResult.failed(getName(), message);
    }

    private static String duplicate(Order order) {
        return "Duplicate order for sessionId=" + order.getSessionId() + " and clOrdId=" + order.getClOrdId();
    }

    private static String usedOrderId(Order order) {
        return "orderId " + order.getOrderId() + " is already used by another order";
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
