package org.example.oms.service.command.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import org.example.common.model.Leg;
import org.example.common.model.OrdType;
import org.example.common.model.Order;
import org.example.common.model.Side;
import org.example.common.model.TimeInForce;
import org.example.oms.model.AccountLimit;
import org.example.oms.repository.AccountLimitRepository;
import org.example.oms.repository.OrderRepository;
import org.example.oms.service.limits.PreTradeLimitMetrics;
import org.example.oms.service.limits.PreTradeLimitService;
import org.example.oms.service.limits.ReferencePrice;
import org.example.oms.service.limits.ReferencePriceSource;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.example.oms.service.ReferenceDataService;
import org.example.oms.service.command.tasks.ValidateOrderTask;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * SPEC-0102 AC-7: every declared order rule has a case where an order passes it and one where it
 * refuses with its message; {@link #everyDeclaredRuleHasACase()} fails when a rule is declared
 * without one. The messages of the rules that existed before SPEC-0102 are literals copied from the
 * former {@code ValidateOrderTask} (AC-8).
 */
class OrderRulesTest {

    static final Instant NOW = Instant.parse("2026-12-05T10:00:00Z");

    /** One rule's test case: an order it passes, orders it refuses, and the refusal message of each. */
    record RuleCase(Order passing, List<Refusal> refusing) {
        static RuleCase of(Order.OrderBuilder<?, ?> passing, String message, Order.OrderBuilder<?, ?>... refusing) {
            return new RuleCase(passing.build(),
                    Stream.of(refusing).map(order -> new Refusal(order.build(), message)).toList());
        }
    }

    record Refusal(Order order, String message) {
    }

    static Order.OrderBuilder<?, ?> valid() {
        return Order.builder()
                .symbol("AAPL")
                .side(Side.BUY)
                .account("ACC-1")
                .sessionId("S-1")
                .clOrdId("CL-1")
                .ordType(OrdType.LIMIT)
                .price(new BigDecimal("170"))
                .orderQty(new BigDecimal("100"))
                .timeInForce(TimeInForce.DAY);
    }

    static final Map<String, RuleCase> CASES = new LinkedHashMap<>();

    static {
        CASES.put("symbol-required", RuleCase.of(valid(), "Symbol is required",
                valid().symbol(null), valid().symbol(" ")));
        CASES.put("side-required", RuleCase.of(valid(), "Side is required", valid().side(null)));
        CASES.put("account-required", RuleCase.of(valid(), "Account is required",
                valid().account(null), valid().account("")));
        CASES.put("session-id-required", RuleCase.of(valid(), "SessionId is required",
                valid().sessionId(null), valid().sessionId(" ")));
        CASES.put("cl-ord-id-required", RuleCase.of(valid(), "ClOrdId is required",
                valid().clOrdId(null), valid().clOrdId("")));
        CASES.put("ord-type-required", RuleCase.of(valid(), "Order type is required", valid().ordType(null)));
        CASES.put("order-qty-positive", RuleCase.of(valid(), "Order quantity must be positive",
                valid().orderQty(null), valid().orderQty(BigDecimal.ZERO), valid().orderQty(new BigDecimal("-1"))));
        CASES.put("limit-needs-price", RuleCase.of(valid(), "Limit orders must have a price", valid().price(null)));
        CASES.put("stop-needs-stop-px", RuleCase.of(
                valid().ordType(OrdType.STOP).price(null).stopPx(new BigDecimal("160")),
                "Stop orders must have a stop price",
                valid().ordType(OrdType.STOP).price(null), valid().ordType(OrdType.STOP_LIMIT)));
        CASES.put("stop-limit-needs-price", RuleCase.of(
                valid().ordType(OrdType.STOP_LIMIT).stopPx(new BigDecimal("160")),
                "Stop-limit orders must have a price",
                valid().ordType(OrdType.STOP_LIMIT).stopPx(new BigDecimal("160")).price(null)));
        CASES.put("price-positive", RuleCase.of(valid(), "Price must be positive",
                valid().price(BigDecimal.ZERO), valid().price(new BigDecimal("-1")),
                valid().ordType(OrdType.STOP_LIMIT).stopPx(new BigDecimal("160")).price(BigDecimal.ZERO)));
        CASES.put("stop-px-positive", RuleCase.of(
                valid().ordType(OrdType.STOP).price(null).stopPx(new BigDecimal("160")),
                "Stop price must be positive",
                valid().ordType(OrdType.STOP).price(null).stopPx(BigDecimal.ZERO),
                valid().ordType(OrdType.STOP).price(null).stopPx(new BigDecimal("-1")),
                valid().ordType(OrdType.STOP_LIMIT).stopPx(BigDecimal.ZERO),
                valid().ordType(OrdType.STOP_LIMIT).stopPx(new BigDecimal("-1"))));
        CASES.put("gtc-not-supported", RuleCase.of(valid(), ValidateOrderTask.GTC_NOT_SUPPORTED,
                valid().timeInForce(TimeInForce.GOOD_TILL_CANCEL)));
        CASES.put("gtd-expire-time-required", RuleCase.of(
                valid().timeInForce(TimeInForce.GOOD_TILL_DATE).expireTime(NOW.plusSeconds(60)),
                "expireTime is required for GOOD_TILL_DATE orders",
                valid().timeInForce(TimeInForce.GOOD_TILL_DATE)));
        CASES.put("gtd-expire-time-in-future", RuleCase.of(
                valid().timeInForce(TimeInForce.GOOD_TILL_DATE).expireTime(NOW.plusSeconds(60)),
                "expireTime must be in the future for GOOD_TILL_DATE orders",
                valid().timeInForce(TimeInForce.GOOD_TILL_DATE).expireTime(NOW),
                valid().timeInForce(TimeInForce.GOOD_TILL_DATE).expireTime(NOW.minusSeconds(1))));
        CASES.put("instrument-known", new RuleCase(valid().build(), List.of(
                new Refusal(valid().symbol("ZZZZ").build(), "Unknown or inactive instrument: ZZZZ"),
                new Refusal(valid().symbol("ZZZI").build(), "Unknown or inactive instrument: ZZZI"))));
        CASES.put("account-known", new RuleCase(valid().build(), List.of(
                new Refusal(valid().account("ACC-NOPE").build(), "Unknown or inactive account: ACC-NOPE"),
                new Refusal(valid().account("ACC-INACTIVE").build(), "Unknown or inactive account: ACC-INACTIVE"))));
        CASES.put("no-market-order-under-client-order", RuleCase.of(
                valid().parentOrderId("MKT-PARENT"),
                "Order CLI-PARENT is a client order: place market orders for it with OrderPlaceCmd",
                valid().parentOrderId("CLI-PARENT")));
        // SPEC-0103: ACC-1 may trade 1,000 a time, 100,000 USD notional, 150,000 USD open exposure, of
        // which 100,000 is open; ACC-NOLIM has no limits. The price service quotes AAPL at 50, has no
        // quote for NOQ and is unavailable for DOWN. PreTradeLimitRulesTest covers them in depth.
        CASES.put("account-has-limits", RuleCase.of(valid(), "Account ACC-NOLIM has no pre-trade limits",
                valid().account("ACC-NOLIM")));
        CASES.put("limit-currency-matches", RuleCase.of(valid().settlCurrency("USD"),
                "Account ACC-1: settlement currency CHF differs from its pre-trade limit currency USD",
                valid().settlCurrency("CHF")));
        CASES.put("reference-price-available", new RuleCase(valid().ordType(OrdType.MARKET).price(null).build(), List.of(
                new Refusal(valid().ordType(OrdType.MARKET).price(null).symbol("NOQ").build(),
                        "No reference price is available for NOQ: the price service has no quote"),
                new Refusal(valid().ordType(OrdType.MARKET).price(null).symbol("DOWN").build(),
                        "No reference price is available for DOWN: the price service is unavailable"))));
        CASES.put("max-order-qty", RuleCase.of(valid().orderQty(new BigDecimal("1000")).price(new BigDecimal("1")),
                "Account ACC-1: order quantity 1001 exceeds the maximum order quantity limit of 1000",
                valid().orderQty(new BigDecimal("1001")).price(new BigDecimal("1"))));
        CASES.put("max-order-notional", RuleCase.of(valid().orderQty(new BigDecimal("1000")).price(new BigDecimal("100")),
                "Account ACC-1: order notional 100010 USD exceeds the maximum order notional limit of 100000 USD",
                valid().orderQty(new BigDecimal("1000")).price(new BigDecimal("100.01"))));
        CASES.put("max-open-exposure", RuleCase.of(valid().orderQty(new BigDecimal("500")).price(new BigDecimal("100")),
                "Account ACC-1: open exposure 100000 USD plus this order's 60000 USD exceeds the maximum open "
                        + "exposure limit of 150000 USD",
                valid().orderQty(new BigDecimal("600")).price(new BigDecimal("100"))));
    }

    final ReferenceDataService referenceData = mock(ReferenceDataService.class);
    final OrderRepository orderRepository = mock(OrderRepository.class);
    final AccountLimitRepository accountLimits = mock(AccountLimitRepository.class);
    final ReferencePriceSource prices = mock(ReferencePriceSource.class);
    final OrderRules orderRules;

    OrderRulesTest() {
        // Known and active: AAPL, ACC-1. ZZZZ / ACC-NOPE are absent; ZZZI / ACC-INACTIVE inactive. The
        // service answers false for both (it is the repository query that tells them apart).
        when(referenceData.isActiveInstrument("AAPL")).thenReturn(true);
        when(referenceData.isActiveAccount("ACC-1")).thenReturn(true);
        when(orderRepository.findByOrderId("CLI-PARENT"))
                .thenReturn(Optional.of(Order.builder().orderId("CLI-PARENT").leg(Leg.CLI).build()));
        when(orderRepository.findByOrderId("MKT-PARENT"))
                .thenReturn(Optional.of(Order.builder().orderId("MKT-PARENT").leg(Leg.MKT).build()));
        AccountLimit limit = AccountLimit.builder().account("ACC-1").maxOrderQty(new BigDecimal("1000.00000000"))
                .maxOrderNotional(new BigDecimal("100000.00000000")).maxOpenExposure(new BigDecimal("150000.00000000"))
                .currency("USD").build();
        when(accountLimits.findById("ACC-1")).thenReturn(Optional.of(limit));
        when(accountLimits.findLockedByAccount("ACC-1")).thenReturn(Optional.of(limit));
        when(orderRepository.sumOpenExposure("ACC-1")).thenReturn(new BigDecimal("100000"));
        when(prices.lastPrice("AAPL")).thenReturn(ReferencePrice.quoted(new BigDecimal("50")));
        when(prices.lastPrice("NOQ")).thenReturn(ReferencePrice.noQuote());
        when(prices.lastPrice("DOWN")).thenReturn(ReferencePrice.unavailable());
        orderRules = new OrderRules(referenceData, orderRepository, new PreTradeLimitService(
                accountLimits, orderRepository, prices, new PreTradeLimitMetrics(new SimpleMeterRegistry()),
                mock(jakarta.persistence.EntityManager.class)));
    }

    static Stream<String> ruleIds() {
        return CASES.keySet().stream();
    }

    static Stream<Arguments> refusals() {
        return CASES.entrySet().stream().flatMap(entry -> entry.getValue().refusing().stream()
                .map(refusal -> Arguments.of(entry.getKey(), refusal.order(), refusal.message())));
    }

    OrderRule rule(String id) {
        return orderRules.rules().stream().filter(rule -> rule.id().equals(id)).findFirst()
                .orElseThrow(() -> new AssertionError("no declared rule " + id));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("ruleIds")
    void eachRulePassesItsCase(String ruleId) {
        assertEquals(Optional.empty(), rule(ruleId).evaluate(new OrderRuleInput(CASES.get(ruleId).passing(), NOW)));
    }

    @ParameterizedTest(name = "{0}: {2}")
    @MethodSource("refusals")
    void eachRuleRefusesItsCase(String ruleId, Order order, String message) {
        assertEquals(Optional.of(message), rule(ruleId).evaluate(new OrderRuleInput(order, NOW)));
    }

    /** A parent that is not stored is no client order: the rule passes (the order is created as today). */
    @Test
    void noMarketOrderRulePassesForAnUnknownParent() {
        assertEquals(Optional.empty(), rule("no-market-order-under-client-order")
                .evaluate(new OrderRuleInput(valid().parentOrderId("NO-SUCH-PARENT").build(), NOW)));
    }

    /** The guard: a declared rule without a case (or a case without a rule) fails here, by name. */
    @Test
    void everyDeclaredRuleHasACase() {
        Set<String> declared = new TreeSet<>(orderRules.rules().stream().map(OrderRule::id).toList());
        Set<String> withoutCase = new TreeSet<>(declared);
        withoutCase.removeAll(CASES.keySet());
        Set<String> withoutRule = new TreeSet<>(CASES.keySet());
        withoutRule.removeAll(declared);
        assertTrue(withoutCase.isEmpty(), "declared rules without a test case: " + withoutCase);
        assertTrue(withoutRule.isEmpty(), "test cases without a declared rule: " + withoutRule);
        CASES.forEach((id, ruleCase) -> assertFalse(ruleCase.refusing().isEmpty(), id + " has no refusing case"));
    }

    /** Rules are evaluated in the declared order; the order of the pre-existing rules is kept (AC-8). */
    @Test
    void rulesAreDeclaredInEvaluationOrder() {
        assertEquals(List.copyOf(CASES.keySet()), orderRules.rules().stream().map(OrderRule::id).toList());
    }

    @Test
    void ruleIdsAreUnique() {
        List<String> ids = orderRules.rules().stream().map(OrderRule::id).toList();
        assertEquals(ids.size(), new HashSet<>(ids).size());

        List<OrderRule> duplicated = new ArrayList<>(orderRules.rules());
        duplicated.add(duplicated.get(0));
        assertThrows(IllegalStateException.class, () -> OrderRules.checkUnique(duplicated));
    }

    @Test
    void rulesAreUnmodifiable() {
        assertThrows(UnsupportedOperationException.class, () -> orderRules.rules().clear());
    }
}
