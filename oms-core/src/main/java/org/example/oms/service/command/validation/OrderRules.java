package org.example.oms.service.command.validation;

import static org.example.oms.service.command.validation.OrderRule.always;
import static org.example.oms.service.command.validation.OrderRule.when;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.example.common.model.Leg;
import org.example.common.model.OrdType;
import org.example.common.model.Order;
import org.example.common.model.TimeInForce;
import org.example.oms.repository.OrderRepository;
import org.example.oms.service.ReferenceDataService;
import org.example.oms.service.command.tasks.ValidateOrderTask;
import org.springframework.stereotype.Component;

/**
 * The order rules of order creation, in evaluation order (SPEC-0102): the one place to read them.
 * {@link ValidateOrderTask} evaluates them in this order and refuses on the first that fails.
 *
 * <p>The rules that existed before SPEC-0102 keep their relative order and messages. Each new rule
 * sits after the field rule it depends on, and the cheap field rules run before the two reference
 * data lookups. Every rule id has a pass and a refuse case in {@code OrderRulesTest}, whose guard
 * fails when a rule is added without one.
 */
@Component
public class OrderRules {

    private final List<OrderRule> rules;

    public OrderRules(ReferenceDataService referenceData, OrderRepository orderRepository) {
        this.rules = checkUnique(List.of(
                always("symbol-required", in -> present(order(in).getSymbol()), "Symbol is required"),
                always("side-required", in -> order(in).getSide() != null, "Side is required"),
                always("account-required", in -> present(order(in).getAccount()), "Account is required"),
                always("session-id-required", in -> present(order(in).getSessionId()), "SessionId is required"),
                always("cl-ord-id-required", in -> present(order(in).getClOrdId()), "ClOrdId is required"),
                always("ord-type-required", in -> order(in).getOrdType() != null, "Order type is required"),
                always("order-qty-positive", in -> positive(order(in).getOrderQty()), "Order quantity must be positive"),
                when("limit-needs-price", in -> order(in).getOrdType() == OrdType.LIMIT,
                        in -> order(in).getPrice() != null, "Limit orders must have a price"),
                when("stop-needs-stop-px",
                        in -> order(in).getOrdType() == OrdType.STOP || order(in).getOrdType() == OrdType.STOP_LIMIT,
                        in -> order(in).getStopPx() != null, "Stop orders must have a stop price"),
                when("stop-limit-needs-price", in -> order(in).getOrdType() == OrdType.STOP_LIMIT,
                        in -> order(in).getPrice() != null, "Stop-limit orders must have a price"),
                when("price-positive", in -> order(in).getPrice() != null,
                        in -> positive(order(in).getPrice()), "Price must be positive"),
                when("stop-px-positive", in -> order(in).getStopPx() != null,
                        in -> positive(order(in).getStopPx()), "Stop price must be positive"),
                // GOOD_TILL_CANCEL is withdrawn: an order that never expires is a GTD with a far
                // expireTime (SPEC-0093). The value stays in the contracts so that stored orders still read.
                always("gtc-not-supported", in -> order(in).getTimeInForce() != TimeInForce.GOOD_TILL_CANCEL,
                        ValidateOrderTask.GTC_NOT_SUPPORTED),
                // A GTD order expires at the client's time, so it needs one, still ahead (SPEC-0089),
                // judged at the received time (SPEC-0093 F8). Other times in force have it computed.
                when("gtd-expire-time-required", in -> order(in).getTimeInForce() == TimeInForce.GOOD_TILL_DATE,
                        in -> order(in).getExpireTime() != null, "expireTime is required for GOOD_TILL_DATE orders"),
                when("gtd-expire-time-in-future",
                        in -> order(in).getTimeInForce() == TimeInForce.GOOD_TILL_DATE && order(in).getExpireTime() != null,
                        in -> order(in).getExpireTime().isAfter(in.receivedAt()),
                        "expireTime must be in the future for GOOD_TILL_DATE orders"),
                new OrderRule("instrument-known", in -> present(order(in).getSymbol()),
                        in -> referenceData.isActiveInstrument(order(in).getSymbol()),
                        in -> "Unknown or inactive instrument: " + order(in).getSymbol()),
                new OrderRule("account-known", in -> present(order(in).getAccount()),
                        in -> referenceData.isActiveAccount(order(in).getAccount()),
                        in -> "Unknown or inactive account: " + order(in).getAccount()),
                // A market order under a client order would bypass the placement check (placeQty at
                // most orderQty): it is placed with OrderPlaceCmd instead (SPEC-0022).
                new OrderRule("no-market-order-under-client-order", in -> order(in).getParentOrderId() != null,
                        in -> orderRepository.findByOrderId(order(in).getParentOrderId())
                                .map(parent -> parent.getLeg() != Leg.CLI)
                                .orElse(true),
                        in -> "Order " + order(in).getParentOrderId()
                                + " is a client order: place market orders for it with OrderPlaceCmd")));
    }

    /** The declared rules, in evaluation order; unmodifiable. */
    public List<OrderRule> rules() {
        return rules;
    }

    /** The list itself, when its rule ids are unique; otherwise an {@link IllegalStateException}. */
    static List<OrderRule> checkUnique(List<OrderRule> rules) {
        Set<String> ids = new HashSet<>();
        for (OrderRule rule : rules) {
            if (!ids.add(rule.id())) {
                throw new IllegalStateException("duplicate order rule id: " + rule.id());
            }
        }
        return List.copyOf(rules);
    }

    private static Order order(OrderRuleInput input) {
        return input.order();
    }

    private static boolean present(String value) {
        return value != null && !value.isBlank();
    }

    private static boolean positive(BigDecimal value) {
        return value != null && value.signum() > 0;
    }
}
