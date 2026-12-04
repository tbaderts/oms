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
import org.junit.jupiter.api.Test;

class ValidateOrderTaskTest {

    private static final Instant NOW = Instant.parse("2026-12-02T15:00:00Z");

    private final ValidateOrderTask task = new ValidateOrderTask(
            org.mockito.Mockito.mock(org.example.oms.repository.OrderRepository.class),
            Clock.fixed(NOW, ZoneOffset.UTC));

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
}
