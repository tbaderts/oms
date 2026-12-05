package org.example.oms.service.command.validation;

import static org.example.oms.service.command.validation.OrderRule.always;
import static org.example.oms.service.command.validation.OrderRule.when;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.example.common.model.Leg;
import org.example.common.model.OrdType;
import org.example.common.model.Order;
import org.example.common.model.TimeInForce;
import org.example.common.model.cmd.OrderCreateCmd;
import org.example.oms.model.AccountLimit;
import org.example.oms.repository.OrderRepository;
import org.example.oms.service.ReferenceDataService;
import org.example.oms.service.command.tasks.ValidateOrderTask;
import org.example.oms.service.limits.PreTradeLimitMetrics;
import org.example.oms.service.limits.PreTradeLimitService;
import org.example.oms.service.limits.ReferencePrice;
import org.springframework.stereotype.Component;

/**
 * The order rules of order creation, in evaluation order (SPEC-0102): the one place to read them.
 * {@link ValidateOrderTask} evaluates them in this order and refuses on the first that fails.
 *
 * <p>The rules that existed before SPEC-0102 keep their relative order and messages. Each new rule
 * sits after the field rule it depends on, and the cheap field rules run before the two reference
 * data lookups. Every rule id has a pass and a refuse case in {@code OrderRulesTest}, whose guard
 * fails when a rule is added without one.
 *
 * <p>The six pre-trade limit rules (SPEC-0103) come last; {@link PreTradeLimitService} does their
 * arithmetic and locking, and counts and logs each refusal they make.
 */
@Component
public class OrderRules {

    /** Context metadata the pre-trade limit rules share within one create (SPEC-0103). */
    static final String RESENT = "preTrade.resent";
    static final String LIMITS = "preTrade.limits";
    static final String CHECK_PRICE = "preTrade.checkPrice";
    static final String EXPOSURE = "preTrade.exposure";

    private final List<OrderRule> rules;
    private final OrderRepository orderRepository;
    private final PreTradeLimitService preTrade;

    public OrderRules(ReferenceDataService referenceData, OrderRepository orderRepository, PreTradeLimitService preTrade) {
        this.orderRepository = orderRepository;
        this.preTrade = preTrade;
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
                                + " is a client order: place market orders for it with OrderPlaceCmd"),
                // Pre-trade limits (SPEC-0103), last: they need a known account and a valid order, and the
                // open-exposure rule takes the account's lock, held to commit, so it runs after everything
                // else that can refuse. Each applies to a create only, and not to a resent one, which
                // persist reports as a duplicate.
                new OrderRule("account-has-limits", this::preTradeApplies,
                        in -> limits(in).isPresent(),
                        in -> preTrade.refused("account-has-limits", PreTradeLimitMetrics.NO_LIMITS, order(in), null,
                                order(in).getAccount(), "Account " + order(in).getAccount() + " has no pre-trade limits")),
                new OrderRule("limit-currency-matches",
                        in -> withLimits(in) && present(order(in).getSettlCurrency()),
                        in -> order(in).getSettlCurrency().equalsIgnoreCase(limit(in).getCurrency()),
                        in -> preTrade.refused("limit-currency-matches", PreTradeLimitMetrics.CURRENCY, order(in),
                                limit(in).getCurrency(), order(in).getSettlCurrency(),
                                "Account " + order(in).getAccount() + ": settlement currency " + order(in).getSettlCurrency()
                                        + " differs from its pre-trade limit currency " + limit(in).getCurrency())),
                new OrderRule("reference-price-available",
                        in -> withLimits(in) && PreTradeLimitService.valuedByPriceService(order(in)),
                        in -> checkPrice(in).reason() == ReferencePrice.Reason.QUOTED,
                        in -> preTrade.refused("reference-price-available", PreTradeLimitMetrics.NO_REFERENCE_PRICE,
                                order(in), null, order(in).getSymbol(),
                                "No reference price is available for " + order(in).getSymbol() + ": the price service "
                                        + (checkPrice(in).reason() == ReferencePrice.Reason.NO_QUOTE
                                                ? "has no quote" : "is unavailable"))),
                new OrderRule("max-order-qty", in -> withLimits(in) && order(in).getOrderQty() != null,
                        in -> order(in).getOrderQty().compareTo(limit(in).getMaxOrderQty()) <= 0,
                        in -> preTrade.refused("max-order-qty", PreTradeLimitMetrics.ORDER_QTY, order(in),
                                limit(in).getMaxOrderQty(), order(in).getOrderQty(),
                                "Account " + order(in).getAccount() + ": order quantity " + PreTradeLimitService.plain(order(in).getOrderQty())
                                        + " exceeds the maximum order quantity limit of " + PreTradeLimitService.plain(limit(in).getMaxOrderQty()))),
                new OrderRule("max-order-notional", in -> valued(in),
                        in -> notional(in).compareTo(limit(in).getMaxOrderNotional()) <= 0,
                        in -> preTrade.refused("max-order-notional", PreTradeLimitMetrics.ORDER_NOTIONAL, order(in),
                                limit(in).getMaxOrderNotional(), notional(in),
                                "Account " + order(in).getAccount() + ": order notional " + money(notional(in), in)
                                        + " exceeds the maximum order notional limit of "
                                        + money(limit(in).getMaxOrderNotional(), in))),
                new OrderRule("max-open-exposure", in -> valued(in),
                        in -> withinExposure(in),
                        in -> preTrade.refused("max-open-exposure", PreTradeLimitMetrics.OPEN_EXPOSURE, order(in),
                                exposureLimit(in), exposure(in).open().add(notional(in)),
                                "Account " + order(in).getAccount() + ": open exposure " + money(exposure(in).open(), in)
                                        + " plus this order's " + money(notional(in), in)
                                        + " exceeds the maximum open exposure limit of " + money(exposureLimit(in), in)))));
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

    // ---------------------------------------------------------------------------------------------
    // Pre-trade limits (SPEC-0103). Each value is computed once per create and kept in the context's
    // metadata, so the later rules reuse it: one limit read, at most one price-service call, one lock.
    // ---------------------------------------------------------------------------------------------

    /** A create (or a context without a command, as in rule tests) whose (sessionId, clOrdId) is new. */
    private boolean preTradeApplies(OrderRuleInput in) {
        if (in.context().getCommand() != null && !(in.context().getCommand() instanceof OrderCreateCmd)) {
            return false;
        }
        return !cached(in, RESENT, () -> present(order(in).getSessionId()) && present(order(in).getClOrdId())
                && orderRepository.existsBySessionIdAndClOrdId(order(in).getSessionId(), order(in).getClOrdId()));
    }

    private Optional<AccountLimit> limits(OrderRuleInput in) {
        return cached(in, LIMITS, () -> preTrade.limitsFor(order(in).getAccount()));
    }

    private boolean withLimits(OrderRuleInput in) {
        return preTradeApplies(in) && limits(in).isPresent();
    }

    private AccountLimit limit(OrderRuleInput in) {
        return limits(in).orElseThrow();
    }

    /**
     * The order's check price. A MARKET order's quoted last is also stored on the context's order as its
     * {@code referencePx}, which values it in the open exposure of later creates.
     */
    private ReferencePrice checkPrice(OrderRuleInput in) {
        return cached(in, CHECK_PRICE, () -> {
            ReferencePrice price = preTrade.checkPrice(order(in));
            if (PreTradeLimitService.valuedByPriceService(order(in)) && price.price().isPresent()
                    && in.context().getOrder() != null) {
                in.context().setOrder(in.context().getOrder().toBuilder().referencePx(price.price().get()).build());
            }
            return price;
        });
    }

    /** A create of an account with limits, with a positive quantity and a check price. */
    private boolean valued(OrderRuleInput in) {
        return withLimits(in) && positive(order(in).getOrderQty()) && checkPrice(in).price().isPresent();
    }

    private BigDecimal notional(OrderRuleInput in) {
        return preTrade.notional(order(in), checkPrice(in).price().orElseThrow());
    }

    private PreTradeLimitService.Exposure exposure(OrderRuleInput in) {
        return cached(in, EXPOSURE, () -> preTrade.openExposure(order(in).getAccount()));
    }

    /** The exposure limit as re-read under the lock, so a concurrent change of the limit is honoured. */
    private BigDecimal exposureLimit(OrderRuleInput in) {
        return exposure(in).limit().orElseGet(() -> limit(in)).getMaxOpenExposure();
    }

    private boolean withinExposure(OrderRuleInput in) {
        return exposure(in).open().add(notional(in)).compareTo(exposureLimit(in)) <= 0;
    }

    private String money(BigDecimal amount, OrderRuleInput in) {
        return PreTradeLimitService.plain(amount) + " " + limit(in).getCurrency();
    }

    private static <T> T cached(OrderRuleInput in, String key, java.util.function.Supplier<T> compute) {
        Optional<T> known = in.context().getMetadata(key);
        if (known.isPresent()) {
            return known.get();
        }
        T value = compute.get();
        in.context().putMetadata(key, value);
        return value;
    }
}
