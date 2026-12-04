package org.example.oms.service.lifecycle.tasks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.List;

import org.example.common.model.CancelState;
import org.example.common.model.NoticeSeverity;
import org.example.common.model.Order;
import org.example.common.model.OrderNotice;
import org.example.common.model.State;
import org.example.oms.model.OrderTaskContext;
import org.example.oms.service.lifecycle.LifecycleAction;
import org.example.oms.service.notice.OrderNotices;
import org.example.oms.service.sla.OrderSlaRecorder;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/** SPEC-0094: applying a lifecycle action appends the notice its row names (AC-1, AC-3, AC-7). */
class ApplyLifecycleActionTaskTest {

    private final ApplyLifecycleActionTask task = new ApplyLifecycleActionTask(slaRecorder());

    private static OrderSlaRecorder slaRecorder() {
        OrderSlaRecorder recorder = Mockito.mock(OrderSlaRecorder.class);
        Mockito.when(recorder.stampMarketAck(Mockito.any(), Mockito.any())).thenAnswer(call -> call.getArgument(0));
        return recorder;
    }

    @Test
    void expireAppendsExpiryNotice() {
        Order order = apply(order(State.LIVE, null).rejectReason("earlier refusal").build(), LifecycleAction.EXPIRE,
                "GOOD_TILL_DATE order expired: expire time 2026-12-04T10:00:00Z reached");

        assertEquals(State.EXP, order.getState());
        assertEquals("earlier refusal", order.getRejectReason(), "expiry leaves rejectReason alone");
        OrderNotice notice = single(order);
        assertEquals(OrderNotices.EXPIRY, notice.type());
        assertEquals(NoticeSeverity.INFO, notice.severity());
        assertEquals("GOOD_TILL_DATE order expired: expire time 2026-12-04T10:00:00Z reached", notice.text());
        assertEquals(order.getTransactTime(), notice.time(), "recorded at the event's transactTime");
    }

    @Test
    void rejectAppendsVenueRejectNotice() {
        Order order = apply(order(State.UNACK, null).text("Sample order").build(), LifecycleAction.REJECT, "Unknown symbol ZZZZ");

        assertEquals(State.REJ, order.getState());
        assertEquals("Unknown symbol ZZZZ", order.getRejectReason());
        assertEquals("Sample order", order.getText(), "the client's text is kept");
        OrderNotice notice = single(order);
        assertEquals(OrderNotices.VENUE_REJECT, notice.type());
        assertEquals(NoticeSeverity.ERROR, notice.severity());
        assertEquals("Unknown symbol ZZZZ", notice.text());
    }

    @Test
    void blankReasonGivesDefaultText() {
        Order order = apply(order(State.UNACK, null).build(), LifecycleAction.REJECT, " ");

        assertNull(order.getRejectReason(), "rejectReason stays null without a reason");
        assertEquals("Order rejected", single(order).text());
    }

    @Test
    void cancelAndReplaceRejectsAreWarnings() {
        Order cancelRejected = apply(order(State.LIVE, CancelState.PCXL).build(), LifecycleAction.CANCEL_REJECT, "Too late to cancel");
        assertEquals(OrderNotices.CANCEL_REJECT, single(cancelRejected).type());
        assertEquals(NoticeSeverity.WARNING, single(cancelRejected).severity());

        Order replaceRejected = apply(order(State.LIVE, CancelState.PMOD).build(), LifecycleAction.REPLACE_REJECT, null);
        assertEquals(OrderNotices.REPLACE_REJECT, single(replaceRejected).type());
        assertEquals(NoticeSeverity.WARNING, single(replaceRejected).severity());
        assertEquals("Replace rejected", single(replaceRejected).text());
    }

    @Test
    void requestsAndSuccessesWriteNoNotice() {
        List<OrderNotice> earlier = OrderNotices.append(null, OrderNotices.CANCEL_REJECT, NoticeSeverity.WARNING, "Too late",
                java.time.Instant.parse("2026-12-04T09:00:00Z"));
        Order requested = apply(order(State.LIVE, CancelState.REJ).rejectReason("Too late").notices(earlier).build(),
                LifecycleAction.CANCEL_REQUEST, null);

        assertNull(requested.getRejectReason(), "a new request clears rejectReason");
        assertEquals(earlier, requested.getNotices(), "but keeps the notices");
        assertNull(apply(order(State.UNACK, null).build(), LifecycleAction.ACCEPT, null).getNotices());
    }

    @Test
    void longReasonTruncatedInNotice() {
        Order order = apply(order(State.UNACK, null).build(), LifecycleAction.REJECT, "r".repeat(300));

        assertEquals(State.REJ, order.getState(), "the reject still applies");
        assertEquals(255, single(order).text().length());
    }

    private Order apply(Order order, LifecycleAction action, String reason) {
        OrderTaskContext context = new OrderTaskContext(order);
        context.setLifecycleAction(action);
        if (reason != null) {
            context.put(ApplyLifecycleActionTask.REASON, reason);
        }
        assertTrue(task.execute(context).isSuccess());
        return context.getOrder();
    }

    private static Order.OrderBuilder<?, ?> order(State state, CancelState cancelState) {
        return Order.builder()
                .orderId("ORD-1")
                .state(state)
                .cancelState(cancelState)
                .orderQty(new BigDecimal("100"))
                .cumQty(BigDecimal.ZERO)
                .leavesQty(new BigDecimal("100"));
    }

    private static OrderNotice single(Order order) {
        assertNotNull(order.getNotices(), "notices written");
        assertEquals(1, order.getNotices().size(), "one notice: " + order.getNotices());
        return order.getNotices().get(0);
    }
}
