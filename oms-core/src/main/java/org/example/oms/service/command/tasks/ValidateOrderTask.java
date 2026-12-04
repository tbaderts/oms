package org.example.oms.service.command.tasks;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;

import org.example.common.model.OrdType;
import org.example.common.model.Order;
import org.example.common.model.TimeInForce;
import org.example.common.orchestration.Task;
import org.example.common.orchestration.TaskExecutionException;
import org.example.common.orchestration.TaskResult;
import org.example.oms.model.OrderTaskContext;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * Task that validates order fields and business rules before order creation. This task ensures the
 * order meets all required validation criteria.
 *
 * <p>Validation rules:
 *
 * <ul>
 *   <li>Required fields: symbol, side, orderQty, ordType, account, sessionId, clOrdId
 *   <li>Order quantity must be positive
 *   <li>Limit orders must have a price
 *   <li>Symbol must not be empty
 *   <li>GOOD_TILL_CANCEL is not accepted (SPEC-0093)
 *   <li>A GOOD_TILL_DATE order has an expireTime after its received time (SPEC-0089, SPEC-0093)
 *   <li>The parent, if named, is not a client order: market orders are placed from a client order with
 *       OrderPlaceCmd (SPEC-0022)
 * </ul>
 *
 * @see <a href="file:///oms-knowledge-base/framework/validation-engine.md">Validation Rules - Order Validation Patterns</a>
 */
@Component
@Slf4j
@lombok.RequiredArgsConstructor
public class ValidateOrderTask implements Task<OrderTaskContext> {

    /** The refusal of a GOOD_TILL_CANCEL order or placement (SPEC-0093). */
    public static final String GTC_NOT_SUPPORTED = "GOOD_TILL_CANCEL is not supported: use GOOD_TILL_DATE with an expireTime";

    private final org.example.oms.repository.OrderRepository orderRepository;
    private final Clock clock;

    @Override
    public TaskResult execute(OrderTaskContext context) throws TaskExecutionException {
        log.debug("Validating order for context: {}", context.getContextId());

        Order order = context.getOrder();
        if (order == null) {
            context.markValidationFailed("Order is null");
            return TaskResult.failed(getName(), "Order is null");
        }

        // Validate required fields
        if (order.getSymbol() == null || order.getSymbol().isBlank()) {
            context.markValidationFailed("Symbol is required");
            return TaskResult.failed(getName(), "Symbol is required");
        }

        if (order.getSide() == null) {
            context.markValidationFailed("Side is required");
            return TaskResult.failed(getName(), "Side is required");
        }

        if (order.getAccount() == null || order.getAccount().isBlank()) {
            context.markValidationFailed("Account is required");
            return TaskResult.failed(getName(), "Account is required");
        }

        if (order.getSessionId() == null || order.getSessionId().isBlank()) {
            context.markValidationFailed("SessionId is required");
            return TaskResult.failed(getName(), "SessionId is required");
        }

        if (order.getClOrdId() == null || order.getClOrdId().isBlank()) {
            context.markValidationFailed("ClOrdId is required");
            return TaskResult.failed(getName(), "ClOrdId is required");
        }

        if (order.getOrdType() == null) {
            context.markValidationFailed("Order type is required");
            return TaskResult.failed(getName(), "Order type is required");
        }

        // Validate order quantity
        if (order.getOrderQty() == null || order.getOrderQty().compareTo(BigDecimal.ZERO) <= 0) {
            context.markValidationFailed("Order quantity must be positive");
            return TaskResult.failed(getName(), "Order quantity must be positive");
        }

        // Validate limit order has price
        if (OrdType.LIMIT == order.getOrdType() && order.getPrice() == null) {
            context.markValidationFailed("Limit orders must have a price");
            return TaskResult.failed(getName(), "Limit orders must have a price");
        }

        // Validate stop orders have stop price
        if ((OrdType.STOP == order.getOrdType() || OrdType.STOP_LIMIT == order.getOrdType())
                && order.getStopPx() == null) {
            context.markValidationFailed("Stop orders must have a stop price");
            return TaskResult.failed(getName(), "Stop orders must have a stop price");
        }

        // GOOD_TILL_CANCEL is withdrawn: an order that never expires is a GTD with a far expireTime
        // (SPEC-0093). The value stays in the contracts so that stored orders still read.
        if (TimeInForce.GOOD_TILL_CANCEL == order.getTimeInForce()) {
            context.markValidationFailed(GTC_NOT_SUPPORTED);
            return TaskResult.failed(getName(), GTC_NOT_SUPPORTED);
        }

        // A GTD order expires at the client's time, so it needs one, still ahead (SPEC-0089). Every
        // other time in force has its expireTime computed; a client's is ignored. "Ahead" is judged at
        // the received time, the instant every other expire time is derived from (SPEC-0093 F8).
        if (TimeInForce.GOOD_TILL_DATE == order.getTimeInForce()) {
            if (order.getExpireTime() == null) {
                context.markValidationFailed("expireTime is required for GOOD_TILL_DATE orders");
                return TaskResult.failed(getName(), "expireTime is required for GOOD_TILL_DATE orders");
            }
            Instant receivedAt = context.getReceivedTime() != null ? context.getReceivedTime() : clock.instant();
            if (!order.getExpireTime().isAfter(receivedAt)) {
                context.markValidationFailed("expireTime must be in the future for GOOD_TILL_DATE orders");
                return TaskResult.failed(getName(), "expireTime must be in the future for GOOD_TILL_DATE orders");
            }
        }

        // A market order under a client order would bypass the placement check (placeQty at most
        // orderQty): it is placed with OrderPlaceCmd instead (SPEC-0022).
        if (order.getParentOrderId() != null
                && orderRepository.findByOrderId(order.getParentOrderId())
                        .map(parent -> parent.getLeg() == org.example.common.model.Leg.CLI)
                        .orElse(false)) {
            String message = "Order " + order.getParentOrderId()
                    + " is a client order: place market orders for it with OrderPlaceCmd";
            context.markValidationFailed(message);
            return TaskResult.failed(getName(), message);
        }

        log.info(
                "Order validation passed for symbol: {}, side: {}, qty: {}",
                order.getSymbol(),
                order.getSide(),
                order.getOrderQty());

        return TaskResult.success(getName(), "Order validation passed");
    }

    @Override
    public int getOrder() {
        return 100; // Execute early in the pipeline
    }
}
