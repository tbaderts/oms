package org.example.oms.service.command.tasks;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import org.example.common.model.OrdType;
import org.example.common.model.Order;
import org.example.common.model.Side;
import org.example.common.model.TimeInForce;
import org.example.common.orchestration.TaskResult;
import org.example.oms.model.OrderTaskContext;
import org.example.oms.service.ReferenceDataService;
import org.example.oms.service.command.validation.OrderRules;
import org.junit.jupiter.api.Test;

class ValidateOrderTaskTest {

    private static final Instant NOW = Instant.parse("2026-12-02T15:00:00Z");

    private final ValidateOrderTask task = new ValidateOrderTask(orderRules(), Clock.fixed(NOW, ZoneOffset.UTC));

    /** The real rule list, with every instrument and account known (SPEC-0102). */
    private static OrderRules orderRules() {
        ReferenceDataService referenceData = org.mockito.Mockito.mock(ReferenceDataService.class);
        org.mockito.Mockito.when(referenceData.isActiveInstrument(org.mockito.ArgumentMatchers.anyString())).thenReturn(true);
        org.mockito.Mockito.when(referenceData.isActiveAccount(org.mockito.ArgumentMatchers.anyString())).thenReturn(true);
        org.example.oms.repository.OrderRepository orders = org.mockito.Mockito.mock(org.example.oms.repository.OrderRepository.class);
        return new OrderRules(referenceData, orders, generousLimits(orders));
    }

    /** SPEC-0103: every account has high USD limits and nothing open; the price service quotes 100. */
    private static org.example.oms.service.limits.PreTradeLimitService generousLimits(
            org.example.oms.repository.OrderRepository orders) {
        org.example.oms.repository.AccountLimitRepository accountLimits =
                org.mockito.Mockito.mock(org.example.oms.repository.AccountLimitRepository.class);
        java.util.Optional<org.example.oms.model.AccountLimit> limit = java.util.Optional.of(
                org.example.oms.model.AccountLimit.builder().account("ACC-1").maxOrderQty(new java.math.BigDecimal("10000000"))
                        .maxOrderNotional(new java.math.BigDecimal("1000000000"))
                        .maxOpenExposure(new java.math.BigDecimal("10000000000000")).currency("USD").build());
        org.mockito.Mockito.when(accountLimits.findById(org.mockito.ArgumentMatchers.anyString())).thenReturn(limit);
        org.mockito.Mockito.when(accountLimits.findLockedByAccount(org.mockito.ArgumentMatchers.anyString())).thenReturn(limit);
        org.mockito.Mockito.when(orders.sumOpenExposure(org.mockito.ArgumentMatchers.anyString())).thenReturn(java.math.BigDecimal.ZERO);
        org.example.oms.service.limits.ReferencePriceSource prices = symbol ->
                org.example.oms.service.limits.ReferencePrice.quoted(new java.math.BigDecimal("100"));
        return new org.example.oms.service.limits.PreTradeLimitService(accountLimits, orders, prices,
                new org.example.oms.service.limits.PreTradeLimitMetrics(new io.micrometer.core.instrument.simple.SimpleMeterRegistry()),
                org.mockito.Mockito.mock(jakarta.persistence.EntityManager.class));
    }

    private static Order.OrderBuilder<?, ?> valid() {
        return Order.builder()
                .symbol("AAPL")
                .side(Side.BUY)
                .account("ACC-1")
                .sessionId("S-1")
                .clOrdId("CL-1")
                .ordType(OrdType.MARKET)
                .orderQty(java.math.BigDecimal.ONE);
    }

    @Test
    void execute_whenSessionIdMissing_returnsFailedValidation() throws Exception {
        Order order = valid().sessionId(null).build();
        OrderTaskContext context = new OrderTaskContext(order);

        TaskResult result = task.execute(context);

        assertEquals(TaskResult.Status.FAILED, result.getStatus());
        assertEquals("SessionId is required", result.getMessage());
        assertEquals("SessionId is required", context.getErrorMessage());
    }

    // SPEC-0089 AC-5
    @Test
    void gtdWithoutExpireTimeFails() throws Exception {
        OrderTaskContext context = new OrderTaskContext(valid().timeInForce(TimeInForce.GOOD_TILL_DATE).build());

        TaskResult result = task.execute(context);

        assertEquals(TaskResult.Status.FAILED, result.getStatus());
        assertEquals("expireTime is required for GOOD_TILL_DATE orders", context.getErrorMessage());
    }

    // SPEC-0089 AC-5: at or before now
    @Test
    void gtdWithPastExpireTimeFails() throws Exception {
        for (Instant expireTime : new Instant[] {NOW, NOW.minusSeconds(1)}) {
            OrderTaskContext context = new OrderTaskContext(
                    valid().timeInForce(TimeInForce.GOOD_TILL_DATE).expireTime(expireTime).build());

            TaskResult result = task.execute(context);

            assertEquals(TaskResult.Status.FAILED, result.getStatus());
            assertEquals("expireTime must be in the future for GOOD_TILL_DATE orders", context.getErrorMessage());
        }
    }

    // SPEC-0089 AC-4: GTD in the future passes; another time in force may carry any expireTime (it is replaced).
    @Test
    void gtdWithFutureExpireTimeAndNonGtdWithPastExpireTimePass() throws Exception {
        assertEquals(TaskResult.Status.SUCCESS, task.execute(new OrderTaskContext(
                valid().timeInForce(TimeInForce.GOOD_TILL_DATE).expireTime(NOW.plusSeconds(60)).build())).getStatus());
        assertEquals(TaskResult.Status.SUCCESS, task.execute(new OrderTaskContext(
                valid().timeInForce(TimeInForce.DAY).expireTime(NOW.minusSeconds(60)).build())).getStatus());
    }

    /**
     * SPEC-0093 AC-8 (F8): "in the future" is judged at the command's received time, the instant its
     * expire time is derived from, not at processing time. Received R, processed R+10 s: R+5 s is ahead.
     */
    @Test
    void goodTillDateCheckedAgainstReceivedTime() throws Exception {
        Instant received = NOW.minusSeconds(10);
        OrderTaskContext context = new OrderTaskContext(
                valid().timeInForce(TimeInForce.GOOD_TILL_DATE).expireTime(received.plusSeconds(5)).build());
        context.setReceivedTime(received);

        assertEquals(TaskResult.Status.SUCCESS, task.execute(context).getStatus(), context.getErrorMessage());
    }

    /** SPEC-0093 AC-8: an expire time at the received time is not in the future. */
    @Test
    void goodTillDateAtReceivedTimeRefused() throws Exception {
        Instant received = NOW.minusSeconds(10);
        OrderTaskContext context = new OrderTaskContext(
                valid().timeInForce(TimeInForce.GOOD_TILL_DATE).expireTime(received).build());
        context.setReceivedTime(received);

        assertEquals(TaskResult.Status.FAILED, task.execute(context).getStatus());
        assertEquals("expireTime must be in the future for GOOD_TILL_DATE orders", context.getErrorMessage());
    }

    /** SPEC-0093 AC-4 (F5): GOOD_TILL_CANCEL is withdrawn; GOOD_TILL_DATE replaces it. */
    @Test
    void refusesGoodTillCancel() throws Exception {
        OrderTaskContext context = new OrderTaskContext(valid().timeInForce(TimeInForce.GOOD_TILL_CANCEL).build());

        assertEquals(TaskResult.Status.FAILED, task.execute(context).getStatus());
        assertEquals("GOOD_TILL_CANCEL is not supported: use GOOD_TILL_DATE with an expireTime", context.getErrorMessage());
    }

    /** SPEC-0102 AC-2: a STOP_LIMIT order needs a price. */
    @Test
    void stopLimitWithoutPriceIsRefused() throws Exception {
        OrderTaskContext context = new OrderTaskContext(
                valid().ordType(OrdType.STOP_LIMIT).stopPx(new java.math.BigDecimal("160")).build());

        assertEquals(TaskResult.Status.FAILED, task.execute(context).getStatus());
        assertEquals("Stop-limit orders must have a price", context.getErrorMessage());
    }

    /** SPEC-0102 AC-2: the stop price of a STOP or STOP_LIMIT order must be positive. */
    @Test
    void stopWithNonPositiveStopPxIsRefused() throws Exception {
        for (OrdType ordType : new OrdType[] {OrdType.STOP, OrdType.STOP_LIMIT}) {
            for (String stopPx : new String[] {"0", "-1"}) {
                OrderTaskContext context = new OrderTaskContext(valid().ordType(ordType)
                        .price(new java.math.BigDecimal("170")).stopPx(new java.math.BigDecimal(stopPx)).build());

                assertEquals(TaskResult.Status.FAILED, task.execute(context).getStatus(), ordType + " " + stopPx);
                assertEquals("Stop price must be positive", context.getErrorMessage());
            }
        }
    }

    /** SPEC-0102 AC-8: the first failing rule in declared order gives the message. */
    @Test
    void firstFailingRuleWins() throws Exception {
        OrderTaskContext context = new OrderTaskContext(
                valid().symbol(null).ordType(OrdType.LIMIT).price(java.math.BigDecimal.ZERO).build());

        TaskResult result = task.execute(context);

        assertEquals(TaskResult.Status.FAILED, result.getStatus());
        assertEquals("Symbol is required", result.getMessage());
        assertEquals("Symbol is required", context.getErrorMessage());
    }
}
