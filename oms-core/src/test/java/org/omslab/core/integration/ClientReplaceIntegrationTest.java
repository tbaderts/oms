package org.omslab.core.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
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
import org.omslab.core.service.command.CommandDispatch;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * SPEC-0023 AC-6 to AC-9 and AC-13: a client order's quantity changes at once within what is placed and
 * filled; its price fans out to the open market orders and applies only if every one accepts.
 */
class ClientReplaceIntegrationTest extends AbstractOrderTreeIntegrationTest {

    @Autowired OrderReplayService replay;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;

    /** The tree of the ACs: C 1000 at 170; M1 400 LIVE with 100 filled; M2 300 UNACK; M3 rejected. */
    record Tree(String c, String m1, String m2, String m3) {}

    Tree tree() throws Exception {
        String c = createClientOrder("1000");
        String m1 = ack(placed(c, "400"));
        fillMarket(m1 + "-F1", m1, "100", "170");
        String m2 = placed(c, "300");
        String m3 = placed(c, "200");
        appliedOk(dispatch(new org.omslab.common.model.cmd.OrderRejectCmd().type("OrderRejectCmd").orderId(m3)));
        Order client = order(c);
        assertEquals(0, new BigDecimal("700").compareTo(client.getPlaceQty()));
        assertEquals(0, new BigDecimal("100").compareTo(client.getCumQty()));
        return new Tree(c, m1, m2, m3);
    }

    /** AC-6: 800 and 1500 apply at once, with a REPLACE, and no market order is asked. */
    @Test
    void quantityWithinPlacedAppliesAtOnce() throws Exception {
        Tree t = tree();
        long m1 = order(t.m1()).getVersion();
        long m2 = order(t.m2()).getVersion();
        String clOrdId = order(t.c()).getClOrdId();

        for (String qty : List.of("800", "1500")) {
            appliedOk(requestReplace(t.c(), qty, null));

            Order c = order(t.c());
            assertEquals(0, new BigDecimal(qty).compareTo(c.getOrderQty()), qty);
            assertEquals(0, new BigDecimal(qty).subtract(new BigDecimal("100")).compareTo(c.getLeavesQty()), qty);
            assertNull(c.getCancelState(), "never pending");
            assertNull(c.getPendingOrderQty());
            assertEquals(clOrdId, c.getClOrdId(), "clOrdId stays");
            assertEquals(Event.REPLACE, lastEvent(t.c()).getEvent());
            assertEquals(null, lastEvent(t.c()).getCausedByOrderId());
        }
        assertEquals(m1, order(t.m1()).getVersion(), "no market order changes");
        assertEquals(m2, order(t.m2()).getVersion(), "no market order changes");
        for (String id : List.of(t.c(), t.m1(), t.m2())) {
            assertTrue(events(id).stream().noneMatch(e -> e.getEvent() == Event.REPLACE_REQUEST), id);
        }
    }

    /** AC-6: below the placed quantity 700, or below the executed 100, is refused. */
    @Test
    void quantityBelowPlacedOrFilledIsRefused() throws Exception {
        Tree t = tree();
        long version = order(t.c()).getVersion();

        refusedWith(requestReplace(t.c(), "600", null), "below the placed quantity 700");
        refusedWith(requestReplace(t.c(), "50", null), "below the executed quantity 100");

        assertEquals(version, order(t.c()).getVersion());
    }

    /** AC-7. */
    @Test
    void priceFansOutToOpenMarketOrders() throws Exception {
        Tree t = tree();
        long m3 = order(t.m3()).getVersion();

        appliedOk(requestReplace(t.c(), null, "171"));

        Order c = order(t.c());
        assertEquals(CancelState.PMOD, c.getCancelState());
        assertEquals(0, new BigDecimal("171").compareTo(c.getPendingPrice()));
        assertEquals(0, new BigDecimal("170").compareTo(c.getPrice()), "unchanged until every market order accepts");
        OrderEvent request = lastEvent(t.c());
        assertEquals(Event.REPLACE_REQUEST, request.getEvent());
        for (String m : List.of(t.m1(), t.m2())) {
            Order market = order(m);
            assertEquals(CancelState.PMOD, market.getCancelState(), m);
            assertEquals(0, new BigDecimal("171").compareTo(market.getPendingPrice()), m);
            OrderEvent childRequest = lastEvent(m);
            assertEquals(Event.REPLACE_REQUEST, childRequest.getEvent());
            assertEquals(t.c(), childRequest.getCausedByOrderId());
            assertEquals(request.getVersion(), childRequest.getCausedByOrderVersion());
            OrderMessage published = (OrderMessage) awaitOrderRecord(m,
                    msg -> msg.getCancelState() == org.omslab.common.model.msg.CancelState.PMOD).value();
            assertEquals(0, new BigDecimal("171").compareTo(published.getPendingPrice()), m);
        }
        assertEquals(m3, order(t.m3()).getVersion(), "a rejected market order is not asked");
    }

    /** AC-8. */
    @Test
    void allReplacedAppliesClientPrice() throws Exception {
        Tree t = tree();
        appliedOk(requestReplace(t.c(), null, "171"));

        appliedOk(venueReplace(t.m1()));
        assertEquals(CancelState.PMOD, order(t.c()).getCancelState(), "M2 still owes its answer");
        assertEquals(Event.CHILD_REPLACE, lastEvent(t.c()).getEvent());
        appliedOk(venueReplace(t.m2()));

        for (String m : List.of(t.m1(), t.m2())) {
            Order market = order(m);
            assertEquals(0, new BigDecimal("171").compareTo(market.getPrice()), m);
            assertNull(market.getPendingPrice(), m);
            assertNull(market.getCancelState(), m);
            assertEquals(Event.REPLACE, lastEvent(m).getEvent());
        }
        Order c = order(t.c());
        assertEquals(0, new BigDecimal("171").compareTo(c.getPrice()));
        assertNull(c.getPendingPrice());
        assertNull(c.getCancelState());
        assertEquals(0, new BigDecimal("700").compareTo(c.getPlaceQty()), "a price replace moves no quantity");
        List<OrderEvent> events = events(t.c());
        OrderEvent childReplace = events.get(events.size() - 2);
        OrderEvent replace = events.get(events.size() - 1);
        assertEquals(Event.CHILD_REPLACE, childReplace.getEvent());
        assertEquals(Event.REPLACE, replace.getEvent());
        assertEquals(t.m2(), replace.getCausedByOrderId());
        assertEquals(lastEvent(t.m2()).getVersion(), replace.getCausedByOrderVersion());
    }

    /** AC-9. */
    @Test
    void oneRefusalKeepsClientPrice() throws Exception {
        Tree t = tree();
        appliedOk(requestReplace(t.c(), null, "171"));

        appliedOk(venueReplace(t.m1()));
        appliedOk(venueCancelReject(t.m2(), "Too late to replace"));

        Order m2 = order(t.m2());
        assertEquals(0, new BigDecimal("170").compareTo(m2.getPrice()));
        assertEquals(CancelState.REJ, m2.getCancelState());
        assertNull(m2.getPendingPrice());
        assertEquals(Event.REPLACE_REJ, lastEvent(t.m2()).getEvent());
        Order c = order(t.c());
        assertEquals(0, new BigDecimal("170").compareTo(c.getPrice()));
        assertEquals(CancelState.REJ, c.getCancelState());
        assertNull(c.getPendingPrice());
        List<Event> kinds = events(t.c()).stream().map(OrderEvent::getEvent).toList();
        assertTrue(kinds.contains(Event.CHILD_REPLACE) && kinds.contains(Event.CHILD_REPLACE_REJ), kinds.toString());
        assertEquals(Event.REPLACE_REJ, kinds.get(kinds.size() - 1), "resolved on the last answer");
        assertEquals(0, new BigDecimal("171").compareTo(order(t.m1()).getPrice()));
    }

    /** SPEC-0094 AC-5: the client order keeps a notice of the replace its market order refused. */
    @Test
    void refusedReplaceWritesNoticeOnClientOrder() throws Exception {
        Tree t = tree();
        appliedOk(requestReplace(t.c(), null, "171"));

        appliedOk(venueReplace(t.m1()));
        appliedOk(venueCancelReject(t.m2(), "Too late to replace"));

        Order c = order(t.c());
        assertEquals(CancelState.REJ, c.getCancelState());
        assertEquals(1, c.getNotices().size(), "one notice: " + c.getNotices());
        org.omslab.common.model.OrderNotice notice = c.getNotices().get(0);
        assertEquals("REPLACE_REJECT", notice.type());
        assertEquals(org.omslab.common.model.NoticeSeverity.WARNING, notice.severity());
        assertEquals(c.getRejectReason(), notice.text());
        Order m2 = order(t.m2());
        assertEquals("Too late to replace", m2.getNotices().get(m2.getNotices().size() - 1).text(),
                "the refusing market order has the venue's notice");
    }

    /** AC-5: while C's price replace is pending (PMOD), another cancel or replace is refused. */
    @Test
    void requestWhilePriceReplacePendingIsRefused() throws Exception {
        Tree t = tree();
        appliedOk(requestReplace(t.c(), null, "171"));
        long c = order(t.c()).getVersion();
        long m1 = order(t.m1()).getVersion();
        long m2 = order(t.m2()).getVersion();

        refusedWith(cancelRequest(t.c()), "already pending");
        refusedWith(requestReplace(t.c(), null, "172"), "already pending");
        refusedWith(requestReplace(t.c(), "900", null), "already pending");

        assertEquals(c, order(t.c()).getVersion());
        assertEquals(m1, order(t.m1()).getVersion());
        assertEquals(m2, order(t.m2()).getVersion());
    }

    /** D10: a client quantity decrease must cover placeQty plus the market orders' pending increases. */
    @Test
    void decreaseCountsPendingIncreases() throws Exception {
        Tree t = tree(); // placeQty 700
        appliedOk(requestReplace(t.m1(), "600", null)); // M1 asks for +200 at the venue
        long version = order(t.c()).getVersion();

        refusedWith(requestReplace(t.c(), "800", null), "below the placed quantity 700");

        assertEquals(version, order(t.c()).getVersion());
        appliedOk(requestReplace(t.c(), "900", null));
        appliedOk(venueReplace(t.m1()));
        Order c = order(t.c());
        assertEquals(0, new BigDecimal("900").compareTo(c.getPlaceQty()));
        assertTrue(c.getPlaceQty().compareTo(c.getOrderQty()) <= 0, "never overplaced");
    }

    /** Design §6: a market order's own cancel or replace is refused while its client's request is pending. */
    @Test
    void marketOrderRequestWhileClientPendingIsRefused() throws Exception {
        Tree t = tree();
        appliedOk(requestReplace(t.c(), null, "171"));
        long m1 = order(t.m1()).getVersion();

        refusedWith(cancelRequest(t.m1()), "pending on client order");

        assertEquals(m1, order(t.m1()).getVersion());
        assertEquals(CancelState.PMOD, order(t.m1()).getCancelState());
        assertEquals(CancelState.PMOD, order(t.c()).getCancelState(), "still waiting for M1 and M2");
    }

    /** D13: a price fan-out leaves out market orders whose type carries no price. */
    @Test
    void priceFanOutSkipsUnpricedMarketOrders() throws Exception {
        String c = createClientOrder("1000");
        String limit = ack(placed(c, "300"));
        // Such a market order can only be there from before SPEC-0178, which refuses to place it.
        String market = ack(placed(c, "200"));
        jdbc.update("update orders set ord_type = 'MARKET', price = null where order_id = ?", market);
        long marketVersion = order(market).getVersion();

        appliedOk(requestReplace(c, null, "171"));

        assertEquals(CancelState.PMOD, order(limit).getCancelState());
        assertEquals(marketVersion, order(market).getVersion(), "a MARKET order has no price to replace");
        appliedOk(venueReplace(limit));
        assertEquals(0, new BigDecimal("171").compareTo(order(c).getPrice()));
        assertNull(order(c).getCancelState());
    }

    /** D12: a market order filled in full counts as answered; the venue's late refusal no longer decides. */
    @Test
    void filledChildsLateRefusalDoesNotDecide() throws Exception {
        Tree t = tree();
        appliedOk(requestReplace(t.c(), null, "171"));
        fillMarket(t.m1() + "-F2", t.m1(), "300", "170");
        assertEquals(State.FILLED, order(t.m1()).getState());

        appliedOk(venueCancelReject(t.m1(), "Too late to replace"));
        assertEquals(CancelState.PMOD, order(t.c()).getCancelState(), "M2 still owes its answer");
        appliedOk(venueReplace(t.m2()));

        Order c = order(t.c());
        assertEquals(0, new BigDecimal("171").compareTo(c.getPrice()));
        assertNull(c.getCancelState());
        assertEquals(Event.REPLACE, lastEvent(t.c()).getEvent());
    }

    /** SPEC-0188 AC-3: a refusal decides also when another market order confirms after it. */
    @Test
    void refusalBeforeTheLastConfirmationKeepsClientPrice() throws Exception {
        Tree t = tree();
        appliedOk(requestReplace(t.c(), null, "171"));

        appliedOk(venueCancelReject(t.m1(), "Too late to replace"));
        assertEquals(CancelState.PMOD, order(t.c()).getCancelState(), "M2 still owes its answer");
        appliedOk(venueReplace(t.m2()));

        Order c = order(t.c());
        assertEquals(0, new BigDecimal("170").compareTo(c.getPrice()));
        assertEquals(CancelState.REJ, c.getCancelState());
        assertEquals(Event.REPLACE_REJ, lastEvent(t.c()).getEvent());
    }

    /** SPEC-0188 AC-4: a refusal no longer decides once its market order is filled in full. */
    @Test
    void refusalOfAnOrderFilledMeanwhileDoesNotDecide() throws Exception {
        Tree t = tree();
        appliedOk(requestReplace(t.c(), null, "171"));

        appliedOk(venueCancelReject(t.m1(), "Too late to replace"));
        fillMarket(t.m1() + "-F2", t.m1(), "300", "170");
        assertEquals(State.FILLED, order(t.m1()).getState());
        assertEquals(CancelState.PMOD, order(t.c()).getCancelState(), "M2 still owes its answer");
        appliedOk(venueReplace(t.m2()));

        Order c = order(t.c());
        assertEquals(0, new BigDecimal("171").compareTo(c.getPrice()));
        assertNull(c.getCancelState());
        assertEquals(Event.REPLACE, lastEvent(t.c()).getEvent());
    }

    /** SPEC-0188 AC-5: only refusals since the latest request count. */
    @Test
    void earlierRefusalDoesNotCountForALaterReplace() throws Exception {
        Tree t = tree();
        appliedOk(requestReplace(t.c(), null, "171"));
        appliedOk(venueReplace(t.m1()));
        appliedOk(venueCancelReject(t.m2(), "Too late to replace"));
        assertEquals(CancelState.REJ, order(t.c()).getCancelState());

        appliedOk(requestReplace(t.c(), null, "172"));
        appliedOk(venueReplace(t.m1()));
        appliedOk(venueReplace(t.m2()));

        Order c = order(t.c());
        assertEquals(0, new BigDecimal("172").compareTo(c.getPrice()));
        assertNull(c.getCancelState());
        assertEquals(Event.REPLACE, lastEvent(t.c()).getEvent());
    }

    /** AC-13: the query API shows the pending values while a replace is pending, and none after. */
    @Test
    void pendingValuesAreVisibleAndCleared() throws Exception {
        Tree t = tree();
        appliedOk(requestReplace(t.c(), null, "171"));
        String standalone = createDefaultOrder("100");
        ack(standalone);
        appliedOk(requestReplace(standalone, "80", "172"));

        assertPending(queryOrder(t.c()), null, "171");
        assertPending(queryOrder(t.m1()), null, "171");
        assertPending(queryOrder(standalone), "80", "172");

        appliedOk(venueReplace(t.m1()));
        appliedOk(venueReplace(t.m2()));
        appliedOk(venueReplace(standalone));

        for (String id : List.of(t.c(), t.m1(), t.m2(), standalone)) {
            String dto = queryOrder(id);
            assertNull(field(dto, "pendingOrderQty"), id);
            assertNull(field(dto, "pendingPrice"), id);
        }
        assertEquals(0, new BigDecimal("80").compareTo(
                new BigDecimal(com.jayway.jsonpath.JsonPath.read(queryOrder(standalone), "$.orderQty").toString())));
    }

    private String queryOrder(String orderId) throws Exception {
        return mockMvc().perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/api/query/orders/" + orderId))
                .andReturn().getResponse().getContentAsString();
    }

    /** A field of the DTO, null when absent: the API leaves null fields out. */
    private static Object field(String dto, String name) {
        return com.jayway.jsonpath.JsonPath.using(com.jayway.jsonpath.Configuration.defaultConfiguration()
                        .addOptions(com.jayway.jsonpath.Option.DEFAULT_PATH_LEAF_TO_NULL))
                .parse(dto).read("$." + name);
    }

    private static void assertPending(String dto, String qty, String price) {
        Object pendingQty = field(dto, "pendingOrderQty");
        Object pendingPrice = field(dto, "pendingPrice");
        if (qty == null) {
            assertNull(pendingQty, dto);
        } else {
            assertEquals(0, new BigDecimal(qty).compareTo(new BigDecimal(pendingQty.toString())), dto);
        }
        assertEquals(0, new BigDecimal(price).compareTo(new BigDecimal(pendingPrice.toString())), dto);
    }

    /** AC-13: a quantity and a price together: the quantity applies at once, the price fans out; replay matches. */
    @Test
    void quantityAndPriceTogetherAndReplay() throws Exception {
        Tree t = tree();

        appliedOk(requestReplace(t.c(), "900", "171"));

        Order c = order(t.c());
        assertEquals(0, new BigDecimal("900").compareTo(c.getOrderQty()));
        assertEquals(0, new BigDecimal("800").compareTo(c.getLeavesQty()));
        assertEquals(CancelState.PMOD, c.getCancelState());
        assertNull(c.getPendingOrderQty(), "the quantity is already applied");
        assertEquals(0, new BigDecimal("171").compareTo(c.getPendingPrice()));
        OrderMessage published = (OrderMessage) awaitOrderRecord(t.c(),
                msg -> msg.getCancelState() == org.omslab.common.model.msg.CancelState.PMOD).value();
        assertEquals(0, new BigDecimal("171").compareTo(published.getPendingPrice()));

        appliedOk(venueReplace(t.m1()));
        appliedOk(venueReplace(t.m2()));
        assertEquals(0, new BigDecimal("171").compareTo(order(t.c()).getPrice()));
        assertEquals(State.LIVE, order(t.c()).getState());

        for (String id : List.of(t.c(), t.m1(), t.m2(), t.m3())) {
            assertReplayEquals(order(id), replay.replay(id).orElseThrow());
            assertTrue(replay.isContiguous(id), id);
        }
    }
}
