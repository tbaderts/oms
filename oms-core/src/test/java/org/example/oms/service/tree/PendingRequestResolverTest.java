package org.example.oms.service.tree;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.Optional;

import org.example.common.model.CancelState;
import org.example.common.model.Leg;
import org.example.common.model.NoticeSeverity;
import org.example.common.model.Order;
import org.example.common.model.OrderNotice;
import org.example.common.model.State;
import org.example.common.state.OrderStateMachines;
import org.example.oms.model.Event;
import org.example.oms.model.OrderEvent;
import org.example.oms.repository.OrderEventRepository;
import org.example.oms.repository.OrderRepository;
import org.example.oms.service.Cause;
import org.example.oms.service.OrderEventAppender;
import org.example.oms.service.notice.OrderNotices;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** SPEC-0023: how a client order's pending cancel or replace resolves once no market order owes an answer. */
class PendingRequestResolverTest {

    private final OrderRepository orders = mock(OrderRepository.class);
    private final OrderEventRepository events = mock(OrderEventRepository.class);
    private final OrderEventAppender appender = mock(OrderEventAppender.class);
    private final PendingRequestResolver resolver =
            new PendingRequestResolver(orders, events, appender, new OrderStateMachines());
    private final Cause cause = new Cause("M2", 4L);

    @BeforeEach
    void savesWhatItIsGiven() {
        when(orders.saveAndFlush(any(Order.class))).thenAnswer(invocation -> invocation.getArgument(0));
    }

    private static Order client(State state, CancelState cancelState) {
        return Order.builder().orderId("C").rootOrderId("C").leg(Leg.CLI).state(state).cancelState(cancelState)
                .orderQty(new BigDecimal("1000")).cumQty(new BigDecimal("100")).leavesQty(new BigDecimal("900"))
                .placeQty(new BigDecimal("100")).price(new BigDecimal("170")).pendingPrice(new BigDecimal("171")).build();
    }

    private Order resolved() {
        ArgumentCaptor<Order> saved = ArgumentCaptor.forClass(Order.class);
        verify(orders).saveAndFlush(saved.capture());
        return saved.getValue();
    }

    @Test
    void waitsWhileAMarketOrderStillOwesAnAnswer() {
        when(orders.existsPendingChild("C", CancelState.PCXL)).thenReturn(true);

        assertTrue(resolver.resolve(client(State.LIVE, CancelState.PCXL), null, cause).isEmpty());

        verify(appender, never()).appendFollowUpEvent(any(), any(), any(), any());
    }

    @Test
    void nothingPendingNothingToResolve() {
        assertTrue(resolver.resolve(client(State.LIVE, null), null, cause).isEmpty());
        assertTrue(resolver.resolve(client(State.LIVE, CancelState.REJ), null, cause).isEmpty());
    }

    @Test
    void cancelWithNothingOpenCancelsTheClient() {
        resolver.resolve(client(State.LIVE, CancelState.PCXL), null, cause);

        Order c = resolved();
        assertEquals(State.CXL, c.getState());
        assertEquals(CancelState.CXL, c.getCancelState());
        assertEquals(0, BigDecimal.ZERO.compareTo(c.getLeavesQty()));
        verify(appender).appendFollowUpEvent(any(), eq(Event.CXL), any(), eq(cause));
    }

    @Test
    void cancelWithAnOpenMarketOrderIsRejected() {
        when(orders.existsOpenChild("C")).thenReturn(true);

        resolver.resolve(client(State.LIVE, CancelState.PCXL), null, cause);

        Order c = resolved();
        assertEquals(State.LIVE, c.getState());
        assertEquals(CancelState.REJ, c.getCancelState());
        assertEquals(0, new BigDecimal("900").compareTo(c.getLeavesQty()));
        verify(appender).appendFollowUpEvent(any(), eq(Event.CXL_REJ), any(), eq(cause));
    }

    @Test
    void cancelOfAFilledClientIsRejected() {
        resolver.resolve(client(State.FILLED, CancelState.PCXL), null, cause);

        assertEquals(CancelState.REJ, resolved().getCancelState());
        verify(appender).appendFollowUpEvent(any(), eq(Event.CXL_REJ), any(), eq(cause));
    }

    /** D12: a refusal recorded by a market order no longer open (filled in full) does not decide. */
    @Test
    void aRefusalFromAFilledMarketOrderDoesNotDecide() {
        when(events.findTopByOrderIdAndEventOrderByVersionDesc("C", Event.REPLACE_REQUEST))
                .thenReturn(Optional.of(OrderEvent.builder().id(40L).build()));
        when(events.existsByRootOrderIdAndEventAndIdGreaterThan("C", Event.REPLACE_REJ, 40L)).thenReturn(true);
        when(orders.existsOpenChildRefusedReplaceSince("C", 40L)).thenReturn(false);

        resolver.resolve(client(State.LIVE, CancelState.PMOD), null, cause);

        assertEquals(0, new BigDecimal("171").compareTo(resolved().getPrice()));
        verify(appender).appendFollowUpEvent(any(), eq(Event.REPLACE), any(), eq(cause));
    }

    @Test
    void replaceAcceptedByAllAppliesThePrice() {
        when(events.findTopByOrderIdAndEventOrderByVersionDesc("C", Event.REPLACE_REQUEST))
                .thenReturn(Optional.of(OrderEvent.builder().id(40L).build()));

        resolver.resolve(client(State.LIVE, CancelState.PMOD), null, cause);

        Order c = resolved();
        assertEquals(0, new BigDecimal("171").compareTo(c.getPrice()));
        assertNull(c.getPendingPrice());
        assertNull(c.getCancelState());
        verify(appender).appendFollowUpEvent(any(), eq(Event.REPLACE), any(), eq(cause));
    }

    @Test
    void replaceRefusedByAnOpenMarketOrderKeepsThePrice() {
        when(events.findTopByOrderIdAndEventOrderByVersionDesc("C", Event.REPLACE_REQUEST))
                .thenReturn(Optional.of(OrderEvent.builder().id(40L).build()));
        when(orders.existsOpenChildRefusedReplaceSince("C", 40L)).thenReturn(true);

        resolver.resolve(client(State.LIVE, CancelState.PMOD), null, cause);

        Order c = resolved();
        assertEquals(0, new BigDecimal("170").compareTo(c.getPrice()));
        assertNull(c.getPendingPrice());
        assertEquals(CancelState.REJ, c.getCancelState());
        verify(appender).appendFollowUpEvent(any(), eq(Event.REPLACE_REJ), any(), eq(cause));
    }

    /** SPEC-0094 AC-5: a refused replace also leaves a notice on the client order. */
    @Test
    void refusedReplaceWritesNotice() {
        when(events.findTopByOrderIdAndEventOrderByVersionDesc("C", Event.REPLACE_REQUEST))
                .thenReturn(Optional.of(OrderEvent.builder().id(40L).build()));
        when(orders.existsOpenChildRefusedReplaceSince("C", 40L)).thenReturn(true);

        resolver.resolve(client(State.LIVE, CancelState.PMOD), null, cause);

        Order c = resolved();
        OrderNotice notice = single(c);
        assertEquals(OrderNotices.REPLACE_REJECT, notice.type());
        assertEquals(NoticeSeverity.WARNING, notice.severity());
        assertEquals(c.getRejectReason(), notice.text());
        assertEquals(c.getTransactTime(), notice.time());
    }

    /** SPEC-0094 AC-5: a refused cancel leaves a notice; a resolved cancel leaves none. */
    @Test
    void refusedCancelWritesNotice() {
        when(orders.existsOpenChild("C")).thenReturn(true);

        resolver.resolve(client(State.LIVE, CancelState.PCXL), null, cause);

        Order c = resolved();
        OrderNotice notice = single(c);
        assertEquals(OrderNotices.CANCEL_REJECT, notice.type());
        assertEquals(NoticeSeverity.WARNING, notice.severity());
        assertEquals(c.getRejectReason(), notice.text());
    }

    @Test
    void resolvedCancelWritesNoNotice() {
        resolver.resolve(client(State.LIVE, CancelState.PCXL), null, cause);

        assertNull(resolved().getNotices());
    }

    private static OrderNotice single(Order order) {
        assertEquals(1, order.getNotices() == null ? 0 : order.getNotices().size(), "one notice: " + order.getNotices());
        return order.getNotices().get(0);
    }
}
