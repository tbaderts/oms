package org.example.oms.service.limits;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;

import org.example.common.model.OrdType;
import org.example.common.model.Order;
import org.example.common.model.Side;
import org.example.common.model.TimeInForce;
import org.example.common.model.cmd.OrderCancelCmd;
import org.example.common.model.cmd.OrderCreateCmd;
import org.example.oms.model.AccountLimit;
import org.example.oms.model.OrderTaskContext;
import org.example.oms.repository.AccountLimitRepository;
import org.example.oms.repository.OrderRepository;
import org.example.oms.service.ReferenceDataService;
import org.example.oms.service.command.validation.OrderRule;
import org.example.oms.service.command.validation.OrderRuleInput;
import org.example.oms.service.command.validation.OrderRules;
import org.junit.jupiter.api.Test;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/**
 * SPEC-0103 AC-1, AC-2, AC-3, AC-5, AC-6, AC-7, AC-10: the six pre-trade limit rules of
 * {@link OrderRules}, one passing and one refusing case each with the exact message, against account
 * {@code A} with a maximum order quantity of 1,000, a maximum order notional of 100,000 and a maximum
 * open exposure of 150,000 USD.
 */
class PreTradeLimitRulesTest {

    static final Instant NOW = Instant.parse("2026-12-05T10:00:00Z");

    final AccountLimitRepository accountLimits = mock(AccountLimitRepository.class);
    final OrderRepository orders = mock(OrderRepository.class);
    final ReferencePriceSource prices = mock(ReferencePriceSource.class);
    final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    final OrderRules orderRules;

    PreTradeLimitRulesTest() {
        AccountLimit limit = AccountLimit.builder().account("A").maxOrderQty(new BigDecimal("1000.00000000"))
                .maxOrderNotional(new BigDecimal("100000.00000000")).maxOpenExposure(new BigDecimal("150000.00000000"))
                .currency("USD").build();
        when(accountLimits.findById("A")).thenReturn(Optional.of(limit));
        when(accountLimits.findLockedByAccount("A")).thenReturn(Optional.of(limit));
        when(accountLimits.findById("NOLIM")).thenReturn(Optional.empty());
        when(orders.sumOpenExposure("A")).thenReturn(new BigDecimal("100000"));
        when(prices.lastPrice("AAPL")).thenReturn(ReferencePrice.quoted(new BigDecimal("50")));
        when(prices.lastPrice("NOQ")).thenReturn(ReferencePrice.noQuote());
        when(prices.lastPrice("DOWN")).thenReturn(ReferencePrice.unavailable());
        PreTradeLimitService service = new PreTradeLimitService(accountLimits, orders, prices, new PreTradeLimitMetrics(registry),
                org.mockito.Mockito.mock(jakarta.persistence.EntityManager.class));
        orderRules = new OrderRules(mock(ReferenceDataService.class), orders, service);
    }

    static Order.OrderBuilder<?, ?> order() {
        return Order.builder().symbol("AAPL").side(Side.BUY).account("A").sessionId("S-1").clOrdId("CL-1")
                .ordType(OrdType.LIMIT).price(new BigDecimal("10")).orderQty(new BigDecimal("100"))
                .timeInForce(TimeInForce.DAY);
    }

    static OrderTaskContext createContext(Order order) {
        OrderTaskContext context = new OrderTaskContext(order);
        context.setCommand(OrderCreateCmd.builder().build());
        return context;
    }

    OrderRule rule(String id) {
        return orderRules.rules().stream().filter(rule -> rule.id().equals(id)).findFirst()
                .orElseThrow(() -> new AssertionError("no declared rule " + id));
    }

    Optional<String> evaluate(String ruleId, Order order) {
        return rule(ruleId).evaluate(new OrderRuleInput(order, NOW, createContext(order)));
    }

    double refusals(String limit) {
        return registry.get("oms.pretrade.limit.refusals").tag("limit", limit).counter().count();
    }

    @Test
    void limitRulesComeLastInDeclaredOrder() {
        var ids = orderRules.rules().stream().map(OrderRule::id).toList();
        assertEquals(java.util.List.of("account-has-limits", "limit-currency-matches", "reference-price-available",
                "max-order-qty", "max-order-notional", "max-open-exposure"), ids.subList(ids.size() - 6, ids.size()));
    }

    @Test
    void maxOrderQty_refusesAboveAndAcceptsEqual() {
        assertEquals(Optional.empty(), evaluate("max-order-qty", order().orderQty(new BigDecimal("1000")).build()));
        assertEquals(Optional.of("Account A: order quantity 1001 exceeds the maximum order quantity limit of 1000"),
                evaluate("max-order-qty", order().orderQty(new BigDecimal("1001")).build()));
    }

    @Test
    void maxOrderNotional_refusesAboveAndAcceptsEqual() {
        assertEquals(Optional.empty(), evaluate("max-order-notional",
                order().orderQty(new BigDecimal("1000")).price(new BigDecimal("100")).build()));
        assertEquals(Optional.of("Account A: order notional 100010 USD exceeds the maximum order notional limit of 100000 USD"),
                evaluate("max-order-notional", order().orderQty(new BigDecimal("1000")).price(new BigDecimal("100.01")).build()));
        // AC-2: a STOP order is valued at its stop price
        assertEquals(Optional.empty(), evaluate("max-order-notional", order().ordType(OrdType.STOP).price(null)
                .stopPx(new BigDecimal("100.00")).orderQty(new BigDecimal("1000")).build()));
    }

    @Test
    void maxOpenExposure_refusesAboveAndAcceptsEqual() {
        // open 100,000: 500 @ 100 reaches the 150,000 limit exactly, 600 @ 100 passes it
        assertEquals(Optional.empty(), evaluate("max-open-exposure",
                order().orderQty(new BigDecimal("500")).price(new BigDecimal("100")).build()));
        assertEquals(Optional.of("Account A: open exposure 100000 USD plus this order's 60000 USD exceeds the maximum "
                        + "open exposure limit of 150000 USD"),
                evaluate("max-open-exposure", order().orderQty(new BigDecimal("600")).price(new BigDecimal("100")).build()));
        verify(accountLimits, times(2)).findLockedByAccount("A");
    }

    @Test
    void accountHasLimits_refusesMissingRow() {
        assertEquals(Optional.empty(), evaluate("account-has-limits", order().build()));
        assertEquals(Optional.of("Account NOLIM has no pre-trade limits"),
                evaluate("account-has-limits", order().account("NOLIM").build()));
        // the later rules do not apply to an account without limits
        assertEquals(Optional.empty(), evaluate("max-order-qty", order().account("NOLIM").build()));
    }

    @Test
    void limitCurrencyMatches_refusesOtherCurrencyCaseInsensitive() {
        assertEquals(Optional.empty(), evaluate("limit-currency-matches", order().build()));
        assertEquals(Optional.empty(), evaluate("limit-currency-matches", order().settlCurrency("usd").build()));
        assertEquals(Optional.of("Account A: settlement currency CHF differs from its pre-trade limit currency USD"),
                evaluate("limit-currency-matches", order().settlCurrency("CHF").build()));
    }

    @Test
    void referencePriceAvailable_refusesNoQuoteAndUnavailable_andSetsReferencePx() {
        Order market = order().ordType(OrdType.MARKET).price(null).build();
        OrderTaskContext context = createContext(market);
        assertEquals(Optional.empty(), rule("reference-price-available").evaluate(new OrderRuleInput(market, NOW, context)));
        assertEquals(new BigDecimal("50"), context.getOrder().getReferencePx());

        assertEquals(Optional.of("No reference price is available for NOQ: the price service has no quote"),
                evaluate("reference-price-available", order().ordType(OrdType.MARKET).price(null).symbol("NOQ").build()));
        assertEquals(Optional.of("No reference price is available for DOWN: the price service is unavailable"),
                evaluate("reference-price-available", order().ordType(OrdType.MARKET).price(null).symbol("DOWN").build()));

        // a priced order never asks the price service and stores no reference price
        Order limit = order().symbol("IBM").build();
        OrderTaskContext limitContext = createContext(limit);
        assertEquals(Optional.empty(), rule("reference-price-available").evaluate(new OrderRuleInput(limit, NOW, limitContext)));
        assertNull(limitContext.getOrder().getReferencePx());
        verify(prices, never()).lastPrice("IBM");
        verify(prices, times(1)).lastPrice("DOWN");
    }

    @Test
    void marketOrderIsValuedAtTheQuoteOnce() {
        // AC-5: 3,000 × 50 = 150,000 > 100,000 notional limit
        Order market = order().ordType(OrdType.MARKET).price(null).orderQty(new BigDecimal("3000")).build();
        OrderTaskContext context = createContext(market);
        OrderRuleInput input = new OrderRuleInput(market, NOW, context);
        assertEquals(Optional.empty(), rule("reference-price-available").evaluate(input));
        assertEquals(Optional.of("Account A: order notional 150000 USD exceeds the maximum order notional limit of 100000 USD"),
                rule("max-order-notional").evaluate(input));
        verify(prices, times(1)).lastPrice("AAPL");
    }

    @Test
    void rulesSkipNonCreateAndResentCreate() {
        Order tooLarge = order().orderQty(new BigDecimal("5000")).build();

        OrderTaskContext cancel = new OrderTaskContext(tooLarge);
        cancel.setCommand(OrderCancelCmd.builder().build());
        assertEquals(Optional.empty(), rule("max-order-qty").evaluate(new OrderRuleInput(tooLarge, NOW, cancel)));

        when(orders.existsBySessionIdAndClOrdId("S-1", "CL-RESENT")).thenReturn(true);
        Order resent = order().clOrdId("CL-RESENT").account("NOLIM").build();
        OrderTaskContext context = createContext(resent);
        for (OrderRule rule : orderRules.rules().subList(orderRules.rules().size() - 6, orderRules.rules().size())) {
            assertEquals(Optional.empty(), rule.evaluate(new OrderRuleInput(resent, NOW, context)), rule.id());
        }
        // asked once per create, then cached in the context
        verify(orders, times(1)).existsBySessionIdAndClOrdId("S-1", "CL-RESENT");
        verify(accountLimits, never()).findById("NOLIM");
    }

    @Test
    void refusalIncrementsCounterWithLimitTag() {
        evaluate("account-has-limits", order().account("NOLIM").build());
        evaluate("limit-currency-matches", order().settlCurrency("CHF").build());
        evaluate("reference-price-available", order().ordType(OrdType.MARKET).price(null).symbol("NOQ").build());
        evaluate("max-order-qty", order().orderQty(new BigDecimal("1001")).build());
        evaluate("max-order-notional", order().orderQty(new BigDecimal("1000")).price(new BigDecimal("100.01")).build());
        evaluate("max-open-exposure", order().orderQty(new BigDecimal("600")).price(new BigDecimal("100")).build());
        // a passing order counts nothing
        evaluate("max-order-qty", order().build());

        for (String limit : PreTradeLimitMetrics.LIMITS) {
            assertEquals(1.0, refusals(limit), limit);
        }
    }
}
