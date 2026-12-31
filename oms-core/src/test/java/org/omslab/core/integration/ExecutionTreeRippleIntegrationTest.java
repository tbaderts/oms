package org.omslab.core.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

import org.omslab.common.model.Order;
import org.omslab.common.model.State;
import org.omslab.core.model.Event;
import org.omslab.core.model.OrderEvent;
import org.omslab.core.service.OrderReplayService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * SPEC-0030 AC-8 and AC-10: a bust, whack or correction of a market order's execution ripples to its
 * client order in the same transaction.
 */
class ExecutionTreeRippleIntegrationTest extends AbstractOrderTreeIntegrationTest {

    @Autowired OrderReplayService replay;

    /** C 1000; M1 400 FILLED by F1 400 at 170; M2 300 LIVE with F2 100 at 172: C cumQty 500, placeQty 700. */
    record Tree(String c, String m1, String m2) {
        String f1() { return m1 + "-F1"; }
        String f2() { return m2 + "-F2"; }
    }

    Tree tree() throws Exception {
        String c = createClientOrder("1000");
        String m1 = ack(placed(c, "400"));
        String m2 = ack(placed(c, "300"));
        fillMarket(m1 + "-F1", m1, "400", "170");
        fillMarket(m2 + "-F2", m2, "100", "172");
        Order client = order(c);
        assertEquals(0, new BigDecimal("500").compareTo(client.getCumQty()));
        assertEquals(0, new BigDecimal("700").compareTo(client.getPlaceQty()));
        assertEquals(State.FILLED, order(m1).getState());
        return new Tree(c, m1, m2);
    }

    /** AC-8. */
    @Test
    void bustOfAFilledMarketOrderReopensItAndTheClient() throws Exception {
        Tree t = tree();

        assertEquals(200, postCommand(bustJson("ExecutionBustCmd", t.m1(), t.f1(), null)).getStatus());

        Order m1 = order(t.m1());
        assertEquals(State.LIVE, m1.getState());
        assertEquals(0, new BigDecimal("400").compareTo(m1.getLeavesQty()));
        Order c = order(t.c());
        assertEquals(State.LIVE, c.getState());
        assertEquals(0, new BigDecimal("100").compareTo(c.getCumQty()));
        assertEquals(0, new BigDecimal("900").compareTo(c.getLeavesQty()));
        assertEquals(0, new BigDecimal("172").compareTo(c.getAvgPx()));
        assertEquals(0, new BigDecimal("700").compareTo(c.getPlaceQty()), "M1 reopened what was busted");
        OrderEvent childBust = lastEvent(t.c());
        assertEquals(Event.CHILD_EXEC_BUST, childBust.getEvent());
        assertEquals(t.m1(), childBust.getCausedByOrderId());
        OrderEvent m1Bust = lastEvent(t.m1());
        assertEquals(Event.EXEC_BUST, m1Bust.getEvent());
        assertEquals(m1Bust.getVersion(), childBust.getCausedByOrderVersion());
    }

    /** AC-8: a FILLED client order goes back to LIVE. */
    @Test
    void bustReopensAFilledClient() throws Exception {
        String c = createClientOrder("400");
        String m = ack(placed(c, "400"));
        fillMarket(m + "-F1", m, "400", "170");
        assertEquals(State.FILLED, order(c).getState());

        assertEquals(200, postCommand(bustJson("ExecutionWhackCmd", m, m + "-F1", null)).getStatus());

        Order client = order(c);
        assertEquals(State.LIVE, client.getState());
        assertEquals(0, BigDecimal.ZERO.compareTo(client.getCumQty()));
        assertEquals(0, new BigDecimal("400").compareTo(client.getLeavesQty()));
        assertEquals(null, client.getAvgPx());
    }

    /** AC-8: a cancelled market order does not reopen, so its busted quantity is unplaced again. */
    @Test
    void bustOnACancelledMarketOrderReturnsPlacedQuantity() throws Exception {
        Tree t = tree();
        appliedOk(venueCancel(t.m2()));
        assertEquals(0, new BigDecimal("500").compareTo(order(t.c()).getPlaceQty()));

        assertEquals(200, postCommand(bustJson("ExecutionBustCmd", t.m2(), t.f2(), null)).getStatus());

        Order m2 = order(t.m2());
        assertEquals(State.CXL, m2.getState());
        assertEquals(0, BigDecimal.ZERO.compareTo(m2.getLeavesQty()));
        Order c = order(t.c());
        assertEquals(0, new BigDecimal("400").compareTo(c.getCumQty()));
        assertEquals(0, new BigDecimal("400").compareTo(c.getPlaceQty()));
        assertEquals(0, new BigDecimal("170").compareTo(c.getAvgPx()));
    }

    /** AC-8: a correction moves the client's executed quantity and average price. */
    @Test
    void correctionRipplesCumQtyAndAvgPx() throws Exception {
        Tree t = tree();

        assertEquals(200, postCommand(correctJson(t.m2(), t.f2(), t.f2() + "-C", "150", "171")).getStatus());

        Order c = order(t.c());
        assertEquals(0, new BigDecimal("550").compareTo(c.getCumQty()));
        assertEquals(0, new BigDecimal("450").compareTo(c.getLeavesQty()));
        assertEquals(0, new BigDecimal("700").compareTo(c.getPlaceQty()));
        BigDecimal avgPx = new BigDecimal("93650").divide(new BigDecimal("550"), 8, RoundingMode.HALF_EVEN); // 400×170 + 150×171
        assertEquals(0, avgPx.compareTo(c.getAvgPx()), c.getAvgPx().toString());
        assertEquals(Event.CHILD_EXEC_CORRECT, lastEvent(t.c()).getEvent());
    }

    /** SPEC-0143 AC-5: a bust and a correction move the client's running notional by their change. */
    @Test
    void bustAndCorrectionMoveTheClientsNotional() throws Exception {
        Tree t = tree();
        assertEquals(0, new BigDecimal("85200").compareTo(order(t.c()).getNotional()), "400 x 170 + 100 x 172");

        assertEquals(200, postCommand(correctJson(t.m2(), t.f2(), t.f2() + "-C", "150", "171")).getStatus());
        assertEquals(0, new BigDecimal("93650").compareTo(order(t.c()).getNotional()), "400 x 170 + 150 x 171");

        assertEquals(200, postCommand(bustJson("ExecutionBustCmd", t.m1(), t.f1(), null)).getStatus());
        assertEquals(0, new BigDecimal("25650").compareTo(order(t.c()).getNotional()), "150 x 171");
        assertEquals(0, executionRepository.sumNotionalByRootOrderId(t.c()).compareTo(order(t.c()).getNotional()));

        assertEquals(200, postCommand(bustJson("ExecutionBustCmd", t.m2(), t.f2() + "-C", null)).getStatus());
        assertEquals(0, order(t.c()).getNotional().signum(), "nothing left, exactly");
        assertEquals(null, order(t.c()).getAvgPx());
    }

    /** A correction up on a finished market order must not overplace its client order. */
    @Test
    void correctionThatWouldOverplaceTheClientIsRefused() throws Exception {
        String c = createClientOrder("1000");
        String m1 = ack(placed(c, "400"));
        fillMarket(m1 + "-F1", m1, "100", "170");
        appliedOk(venueCancel(m1)); // placeQty 100
        placed(c, "900"); // placeQty 1000
        long version = order(c).getVersion();

        var response = postCommand(correctJson(m1, m1 + "-F1", m1 + "-F1-C", "300", "170"));

        assertEquals(400, response.getStatus(), response.getContentAsString());
        assertTrue(response.getContentAsString().contains("client order"), response.getContentAsString());
        assertEquals(version, order(c).getVersion());
    }

    /**
     * D11: a bust reopens a filled market order while its client's cancel is pending. That order was never
     * asked to cancel, so after the last asked one answers the client is cancel-rejected, with a reason that
     * says so; asking again reaches the reopened order.
     */
    @Test
    void bustReopeningUnderPendingCancelResolvesAsRefused() throws Exception {
        Tree t = tree(); // M1 FILLED, M2 LIVE
        appliedOk(cancelRequest(t.c()));
        assertEquals(org.omslab.common.model.CancelState.PCXL, order(t.m2()).getCancelState());
        assertEquals(null, order(t.m1()).getCancelState(), "a filled market order is not asked");

        assertEquals(200, postCommand(bustJson("ExecutionBustCmd", t.m1(), t.f1(), null)).getStatus());
        assertEquals(State.LIVE, order(t.m1()).getState());
        assertEquals(org.omslab.common.model.CancelState.PCXL, order(t.c()).getCancelState(), "M2 still owes its answer");
        appliedOk(venueCancel(t.m2()));

        Order c = order(t.c());
        assertEquals(State.LIVE, c.getState());
        assertEquals(org.omslab.common.model.CancelState.REJ, c.getCancelState());
        assertTrue(c.getRejectReason().contains("a bust reopened one"), c.getRejectReason());

        appliedOk(cancelRequest(t.c()));
        assertEquals(org.omslab.common.model.CancelState.PCXL, order(t.m1()).getCancelState(), "asking again reaches the reopened order");
    }

    /** AC-10. */
    @Test
    void replayEqualsRows() throws Exception {
        Tree t = tree();
        assertEquals(200, postCommand(bustJson("ExecutionBustCmd", t.m1(), t.f1(), null)).getStatus());
        assertEquals(200, postCommand(correctJson(t.m2(), t.f2(), t.f2() + "-C", "150", "171")).getStatus());

        for (String id : List.of(t.c(), t.m1(), t.m2())) {
            Order row = order(id);
            Order replayed = replay.replay(id).orElseThrow();
            assertReplayEquals(row, replayed);
            assertTrue(row.getAvgPx() == null ? replayed.getAvgPx() == null : row.getAvgPx().compareTo(replayed.getAvgPx()) == 0, id);
            assertTrue(replay.isContiguous(id), id);
        }
    }
}
