package org.omslab.core.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.List;

import org.omslab.common.model.CancelState;
import org.omslab.common.model.Order;
import org.omslab.common.model.State;
import org.omslab.common.model.msg.OrderMessage;
import org.omslab.core.model.Event;
import org.omslab.core.model.OrderEvent;
import org.omslab.core.service.OrderReplayService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * SPEC-0023 AC-1 to AC-5 and AC-13: a client cancel fans out to the open market orders, each answer
 * ripples up, and the last answer resolves the client order.
 */
class ClientCancelFanOutIntegrationTest extends AbstractOrderTreeIntegrationTest {

    @Autowired OrderReplayService replay;

    /** The tree of the ACs: C 1000; M1 400 LIVE with 100 filled; M2 300 UNACK; M3 rejected. placeQty 700. */
    record Tree(String c, String m1, String m2, String m3) {}

    Tree tree() throws Exception {
        String c = createClientOrder("1000");
        String m1 = ack(placed(c, "400"));
        fillMarket(m1 + "-F1", m1, "100", "170");
        String m2 = placed(c, "300");
        String m3 = placed(c, "200");
        appliedOk(dispatch(new org.omslab.common.model.cmd.OrderRejectCmd().type("OrderRejectCmd").orderId(m3)));
        assertEquals(0, new BigDecimal("700").compareTo(order(c).getPlaceQty()));
        return new Tree(c, m1, m2, m3);
    }

    /** AC-1. */
    @Test
    void cancelRequestFansOutToOpenMarketOrders() throws Exception {
        Tree t = tree();
        long m3Version = order(t.m3()).getVersion();

        appliedOk(cancelRequest(t.c()));

        Order c = order(t.c());
        assertEquals(State.LIVE, c.getState());
        assertEquals(CancelState.PCXL, c.getCancelState());
        OrderEvent request = lastEvent(t.c());
        assertEquals(Event.CXL_REQUEST, request.getEvent());
        for (String m : List.of(t.m1(), t.m2())) {
            assertEquals(CancelState.PCXL, order(m).getCancelState(), m);
            OrderEvent childRequest = lastEvent(m);
            assertEquals(Event.CXL_REQUEST, childRequest.getEvent());
            assertEquals(t.c(), childRequest.getCausedByOrderId(), "caused by the client's request");
            assertEquals(request.getVersion(), childRequest.getCausedByOrderVersion());
            OrderMessage published = (OrderMessage) awaitOrderRecord(m,
                    msg -> msg.getCancelState() == org.omslab.common.model.msg.CancelState.PCXL).value();
            assertEquals("MKT", published.getLeg());
        }
        assertEquals(m3Version, order(t.m3()).getVersion(), "a rejected market order is not asked");
    }

    /** AC-2. */
    @Test
    void lastCancelAnswerCancelsTheClient() throws Exception {
        Tree t = tree();
        appliedOk(cancelRequest(t.c()));

        appliedOk(venueCancel(t.m1()));

        Order afterFirst = order(t.c());
        assertEquals(CancelState.PCXL, afterFirst.getCancelState(), "M2 still owes its answer");
        assertEquals(0, new BigDecimal("400").compareTo(afterFirst.getPlaceQty()));
        assertEquals(Event.CHILD_CXL, lastEvent(t.c()).getEvent());

        appliedOk(venueCancelAfterAck(t.m2()));

        Order cancelled = order(t.c());
        assertEquals(State.CXL, cancelled.getState());
        assertEquals(CancelState.CXL, cancelled.getCancelState());
        assertEquals(0, BigDecimal.ZERO.compareTo(cancelled.getLeavesQty()));
        assertEquals(0, new BigDecimal("100").compareTo(cancelled.getCumQty()));
        assertEquals(0, new BigDecimal("100").compareTo(cancelled.getPlaceQty()));
        List<OrderEvent> events = events(t.c());
        OrderEvent childCxl = events.get(events.size() - 2);
        OrderEvent cxl = events.get(events.size() - 1);
        assertEquals(Event.CHILD_CXL, childCxl.getEvent());
        assertEquals(Event.CXL, cxl.getEvent());
        long m2Cxl = lastEvent(t.m2()).getVersion();
        for (OrderEvent e : List.of(childCxl, cxl)) {
            assertEquals(t.m2(), e.getCausedByOrderId());
            assertEquals(m2Cxl, e.getCausedByOrderVersion());
        }
        assertEquals(null, cxl.getCommandId(), "the resolution leaves the command's key to CHILD_CXL");
    }

    /** AC-3. */
    @Test
    void partialCancelLeavesClientLiveWithCancelRejected() throws Exception {
        Tree t = tree();
        appliedOk(cancelRequest(t.c()));

        appliedOk(venueCancelReject(t.m1(), "Too late to cancel"));
        appliedOk(venueCancelAfterAck(t.m2()));

        Order c = order(t.c());
        assertEquals(State.LIVE, c.getState());
        assertEquals(CancelState.REJ, c.getCancelState());
        assertEquals(0, new BigDecimal("400").compareTo(c.getPlaceQty()));
        List<Event> kinds = events(t.c()).stream().map(OrderEvent::getEvent).toList();
        assertTrue(kinds.contains(Event.CHILD_CXL_REJ) && kinds.contains(Event.CHILD_CXL), kinds.toString());
        assertEquals(Event.CXL_REJ, kinds.get(kinds.size() - 1), "resolved on the last answer");
        assertEquals(State.LIVE, order(t.m1()).getState());
        assertEquals(CancelState.REJ, order(t.m1()).getCancelState());
    }

    /** AC-3: asking again fans out to the market orders still open only. */
    @Test
    void reRequestFansOutToStillOpenOnly() throws Exception {
        Tree t = tree();
        appliedOk(cancelRequest(t.c()));
        appliedOk(venueCancelReject(t.m1(), "Too late to cancel"));
        appliedOk(venueCancelAfterAck(t.m2()));
        long m2Version = order(t.m2()).getVersion();

        appliedOk(cancelRequest(t.c()));

        assertEquals(CancelState.PCXL, order(t.c()).getCancelState());
        assertEquals(CancelState.PCXL, order(t.m1()).getCancelState());
        assertEquals(m2Version, order(t.m2()).getVersion(), "a cancelled market order is not asked again");

        appliedOk(venueCancel(t.m1()));
        assertEquals(State.CXL, order(t.c()).getState());
    }

    /** AC-4: a market order filled in full while its cancel is pending counts as answered. */
    @Test
    void fillDuringPendingCancelCountsAsAnswered() throws Exception {
        Tree t = tree();
        appliedOk(cancelRequest(t.c()));

        fillMarket(t.m1() + "-F2", t.m1(), "300", "171");
        assertEquals(State.FILLED, order(t.m1()).getState());
        assertEquals(CancelState.PCXL, order(t.c()).getCancelState(), "M2 still owes its answer");
        appliedOk(venueCancelAfterAck(t.m2()));

        Order c = order(t.c());
        assertEquals(State.CXL, c.getState());
        assertEquals(0, new BigDecimal("400").compareTo(c.getCumQty()));
        assertEquals(0, BigDecimal.ZERO.compareTo(c.getLeavesQty()));
        assertEquals(CancelState.CXL, c.getCancelState(), "the client's request is resolved");
        assertTrue(orderRepository.findPendingChildIds(t.c()).isEmpty(), "no open market order awaits an answer");
    }

    /** AC-5: one request at a time on a client order. */
    @Test
    void secondRequestWhilePendingIsRefused() throws Exception {
        Tree t = tree();
        appliedOk(cancelRequest(t.c()));
        long c = order(t.c()).getVersion();
        long m1 = order(t.m1()).getVersion();
        long m2 = order(t.m2()).getVersion();

        refusedWith(cancelRequest(t.c()), "already pending");
        refusedWith(requestReplace(t.c(), null, "171"), "already pending");
        refusedWith(requestReplace(t.c(), "900", null), "already pending");

        assertEquals(c, order(t.c()).getVersion());
        assertEquals(m1, order(t.m1()).getVersion());
        assertEquals(m2, order(t.m2()).getVersion());
    }

    /** D8: no placement from a client order while its cancel is pending. */
    @Test
    void placementWhilePendingIsRefused() throws Exception {
        Tree t = tree();
        appliedOk(cancelRequest(t.c()));
        long version = order(t.c()).getVersion();

        refusedWith(place(t.c(), "100"), "pending on client order");

        assertEquals(version, order(t.c()).getVersion());
        assertEquals(0, new BigDecimal("700").compareTo(order(t.c()).getPlaceQty()));
    }

    /** D9: no client fan-out while an open market order has its own request pending. */
    @Test
    void fanOutRefusedWhileChildRequestPending() throws Exception {
        Tree t = tree();
        appliedOk(requestReplace(t.m1(), "350", null)); // a desk replace on M1: PMOD
        long c = order(t.c()).getVersion();
        long m2 = order(t.m2()).getVersion();

        refusedWith(cancelRequest(t.c()), "awaiting the venue's answer");
        refusedWith(requestReplace(t.c(), null, "171"), "awaiting the venue's answer");

        assertEquals(c, order(t.c()).getVersion());
        assertEquals(m2, order(t.m2()).getVersion());
        assertEquals(CancelState.PMOD, order(t.m1()).getCancelState());

        appliedOk(requestReplace(t.c(), "900", null)); // a quantity-only client replace asks no market order
    }

    /** D11: the last pending market order closed administratively still resolves the client. */
    @Test
    void closeOfLastPendingChildResolves() throws Exception {
        Tree t = tree();
        appliedOk(cancelRequest(t.c()));
        appliedOk(venueCancel(t.m1()));
        ack(t.m2());

        appliedOk(dispatch(new org.omslab.common.model.cmd.OrderCloseCmd().type("OrderCloseCmd").orderId(t.m2())));

        Order c = order(t.c());
        assertEquals(State.CXL, c.getState(), "nothing is left open");
        assertEquals(CancelState.CXL, c.getCancelState());
        OrderEvent cxl = lastEvent(t.c());
        assertEquals(Event.CXL, cxl.getEvent());
        assertEquals(t.m2(), cxl.getCausedByOrderId());
        assertEquals(lastEvent(t.m2()).getVersion(), cxl.getCausedByOrderVersion());
    }

    /** AC-13: causes both ways, and replay equals the stored order. */
    @Test
    void causesAndReplay() throws Exception {
        Tree t = tree();
        appliedOk(cancelRequest(t.c()));
        appliedOk(venueCancelReject(t.m1(), "Too late to cancel"));
        appliedOk(venueCancelAfterAck(t.m2()));

        for (OrderEvent e : events(t.c())) {
            if (e.getCausedByOrderId() != null) {
                OrderEvent cause = eventOf(e.getCausedByOrderId(), e.getCausedByOrderVersion());
                assertTrue(cause.getId() < e.getId(), "the cause comes first: " + e.getEvent());
            }
        }
        for (String m : List.of(t.m1(), t.m2())) {
            OrderEvent request = events(m).stream().filter(e -> e.getEvent() == Event.CXL_REQUEST).findFirst().orElseThrow();
            assertEquals(Event.CXL_REQUEST, eventOf(request.getCausedByOrderId(), request.getCausedByOrderVersion()).getEvent());
        }
        for (String id : List.of(t.c(), t.m1(), t.m2(), t.m3())) {
            assertReplayEquals(order(id), replay.replay(id).orElseThrow());
            assertTrue(replay.isContiguous(id), id);
        }
    }
}
