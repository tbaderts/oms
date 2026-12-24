package org.example.oms.service.command.tasks;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;

import org.example.common.model.Order;
import org.example.common.orchestration.Task;
import org.example.common.orchestration.TaskExecutionException;
import org.example.common.orchestration.TaskResult;
import org.example.oms.model.OrderTaskContext;
import org.example.oms.service.command.validation.OrderRule;
import org.example.oms.service.command.validation.OrderRuleInput;
import org.example.oms.service.command.validation.OrderRules;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Validates an order before it is created: evaluates the declared {@link OrderRules} in their order and
 * refuses on the first that fails (SPEC-0102). The rules, their ids and messages are listed there.
 *
 * <p>"Now" for the rules (a GOOD_TILL_DATE expireTime must be ahead of it) is the command's received
 * time, the instant every other expire time is derived from (SPEC-0093 F8).
 *
 * @see <a href="file:///oms-knowledge-base/framework/validation-engine.md">Validation Rules - Order Validation Patterns</a>
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class ValidateOrderTask implements Task<OrderTaskContext> {

    /** The refusal of a GOOD_TILL_CANCEL order or placement (SPEC-0093). */
    public static final String GTC_NOT_SUPPORTED = "GOOD_TILL_CANCEL is not supported: use GOOD_TILL_DATE with an expireTime";

    private final OrderRules orderRules;
    private final Clock clock;

    @Override
    public TaskResult execute(OrderTaskContext context) throws TaskExecutionException {
        log.debug("Validating order for context: {}", context.getContextId());

        Order order = context.getOrder();
        if (order == null) {
            context.markValidationFailed("Order is null");
            return TaskResult.failed(getName(), "Order is null");
        }

        Instant receivedAt = context.getReceivedTime() != null ? context.getReceivedTime() : clock.instant();
        OrderRuleInput input = new OrderRuleInput(order, receivedAt, context);
        for (OrderRule rule : orderRules.rules()) {
            Optional<String> refusal = rule.evaluate(input);
            if (refusal.isPresent()) {
                log.debug("Order refused by rule {}: clOrdId={}, {}", rule.id(), order.getClOrdId(), refusal.get());
                context.markValidationFailed(refusal.get());
                return TaskResult.failed(getName(), refusal.get());
            }
        }

        log.debug(
                "Order validation passed for symbol: {}, side: {}, qty: {}",
                order.getSymbol(),
                order.getSide(),
                order.getOrderQty());

        return TaskResult.success(getName(), "Order validation passed");
    }
}
