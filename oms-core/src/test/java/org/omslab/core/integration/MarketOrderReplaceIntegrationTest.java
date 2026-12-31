package org.omslab.core.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import org.omslab.common.model.CancelState;
import org.omslab.common.model.Order;
import org.omslab.common.model.State;
import org.omslab.common.model.cmd.OrderCancelRejectCmd;
import org.omslab.common.model.cmd.OrderReplaceCmd;
import org.omslab.common.model.cmd.OrderReplaceRequestCmd;
import org.omslab.common.model.msg.OrderMessage;
import org.omslab.core.model.Event;
import org.omslab.core.model.OrderEvent;
import org.omslab.core.service.command.CommandDispatch;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

/** SPEC-0023 AC-10, AC-11: replacing a market order's quantity and price through the venue. */
class MarketOrderReplaceIntegrationTest extends AbstractOrderTreeIntegrationTest {

    /** AC-10: a standalone market order (100, 30 filled) asks for 80 at 172; the venue confirms. */
    @Test
    void replaceRequestAndConfirm() throws Exception {
        String s = filledStandalone("30");

        applied(dispatch(replaceRequest(s, "80", "172")));

        Order pending = order(s);
        assertEquals(CancelState.PMOD, pending.getCancelState());
        assertEquals(0, new BigDecimal("80").compareTo(pending.getPendingOrderQty()));
        assertEquals(0, new BigDecimal("172").compareTo(pending.getPendingPrice()));
        assertEquals(0, new BigDecimal("100").compareTo(pending.getOrderQty()), "unchanged until the venue confirms");
        assertEquals(Event.REPLACE_REQUEST, last(s).getEvent());
        OrderMessage published = (OrderMessage) awaitOrderRecord(s,
                m -> m.getCancelState() == org.omslab.common.model.msg.CancelState.PMOD).value();
        assertEquals(0, new BigDecimal("80").compareTo(published.getPendingOrderQty()));
        assertEquals(0, new BigDecimal("172").compareTo(published.getPendingPrice()));

        applied(dispatch(new OrderReplaceCmd().type("OrderReplaceCmd").orderId(s)));

        Order replaced = order(s);
        assertEquals(0, new BigDecimal("80").compareTo(replaced.getOrderQty()));
        assertEquals(0, new BigDecimal("50").compareTo(replaced.getLeavesQty()));
        assertEquals(0, new BigDecimal("172").compareTo(replaced.getPrice()));
        assertNull(replaced.getPendingOrderQty());
        assertNull(replaced.getPendingPrice());
        assertNull(replaced.getCancelState());
        assertEquals(State.LIVE, replaced.getState());
        assertEquals(Event.REPLACE, last(s).getEvent());
    }

    /** AC-10: never below what is filled, never a replace that changes nothing, never twice pending. */
    @Test
    void belowFilledIsRefused() throws Exception {
        String s = filledStandalone("30");
        long version = order(s).getVersion();

        assertRefused(dispatch(replaceRequest(s, "20", null)), "below the executed quantity");
        assertRefused(dispatch(replaceRequest(s, "100", "170")), "changes nothing");
        assertEquals(version, order(s).getVersion());

        applied(dispatch(replaceRequest(s, "90", null)));
        assertRefused(dispatch(replaceRequest(s, "95", null)), "pending");
    }

    /** AC-10: the venue refuses a replace with an OrderCancelReject while the order is PMOD. */
    @Test
    void venueRefusalKeepsTheOrdersValues() throws Exception {
        String s = filledStandalone("30");
        applied(dispatch(replaceRequest(s, "80", "172")));

        applied(dispatch(new OrderCancelRejectCmd().type("OrderCancelRejectCmd").orderId(s).text("Too late to replace")));

        Order refused = order(s);
        assertEquals(CancelState.REJ, refused.getCancelState());
        assertNull(refused.getPendingOrderQty());
        assertNull(refused.getPendingPrice());
        assertEquals(0, new BigDecimal("100").compareTo(refused.getOrderQty()));
        assertEquals(0, new BigDecimal("170").compareTo(refused.getPrice()));
        assertEquals("Too late to replace", refused.getRejectReason());
        assertEquals(Event.REPLACE_REJ, last(s).getEvent());
    }

    /** A replace down to the filled quantity leaves nothing open: the order is FILLED. */
    @Test
    void replaceDownToFilledFillsTheOrder() throws Exception {
        String s = filledStandalone("30");
        applied(dispatch(replaceRequest(s, "30", null)));

        applied(dispatch(new OrderReplaceCmd().type("OrderReplaceCmd").orderId(s)));

        assertEquals(State.FILLED, order(s).getState());
        assertEquals(0, BigDecimal.ZERO.compareTo(order(s).getLeavesQty()));
    }

    /** AC-11: M1 placed from C (placeQty 700 of 1000) goes to 500; the venue confirms; C's placeQty is 800. */
    @Test
    void placedMarketOrderReplaceRipplesPlaceQty() throws Exception {
        String c = createClientOrder("1000");
        String m1 = ack(placed(c, "400"));
        placed(c, "300");

        applied(dispatch(replaceRequest(m1, "500", null)));
        assertEquals(0, new BigDecimal("700").compareTo(order(c).getPlaceQty()), "unchanged until the venue confirms");
        applied(venueReplace(m1));

        assertEquals(0, new BigDecimal("500").compareTo(order(m1).getOrderQty()));
        Order client = order(c);
        assertEquals(0, new BigDecimal("800").compareTo(client.getPlaceQty()));
        OrderEvent childReplace = last(c);
        assertEquals(Event.CHILD_REPLACE, childReplace.getEvent());
        assertEquals(m1, childReplace.getCausedByOrderId());
        assertEquals(last(m1).getVersion(), childReplace.getCausedByOrderVersion());
        assertNull(client.getCancelState(), "a market order's own replace leaves the client's cancelState alone");
    }

    /** AC-11: an increase beyond the client's unplaced quantity (300) is refused. */
    @Test
    void increaseBeyondClientUnplacedIsRefused() throws Exception {
        String c = createClientOrder("1000");
        String m1 = ack(placed(c, "400"));
        placed(c, "300");
        long version = order(m1).getVersion();

        assertRefused(dispatch(replaceRequest(m1, "800", null)), "unplaced quantity");
        assertEquals(version, order(m1).getVersion());

        applied(dispatch(replaceRequest(m1, "700", null)));
    }

    /** AC-11, D6: a pending increase is reserved, so a placement can't take the same unplaced quantity. */
    @Test
    void pendingIncreaseIsReservedAgainstPlacement() throws Exception {
        String c = createClientOrder("1000");
        String m1 = ack(placed(c, "400"));
        placed(c, "300");

        applied(dispatch(replaceRequest(m1, "600", null)));

        assertRefused(place(c, "200"), "unplaced quantity 100");
        placed(c, "100");
        assertRefused(place(c, "1"), "unplaced quantity 0");
    }

    /** D14: the venue's confirm is refused when fills since the request put the pending quantity below them. */
    @Test
    void confirmBelowFilledIsRefused() throws Exception {
        String s = filledStandalone("30");
        applied(dispatch(replaceRequest(s, "50", null)));
        assertEquals(201, postFill(s + "-F2", s, "30", null, "170", INSTRUMENT)); // 60 filled now
        long version = order(s).getVersion();

        assertRefused(venueReplace(s), "below the executed quantity");

        assertEquals(version, order(s).getVersion());
        assertEquals(0, new BigDecimal("100").compareTo(order(s).getOrderQty()));
    }

    /** D13: a price only for a priced order type. */
    @Test
    void priceOnUnpricedTypeIsRefused() throws Exception {
        CommandDispatch created = dispatch(new org.omslab.common.model.cmd.OrderCreateCmd().type("OrderCreateCmd")
                .order(newOrder("100").ordType(org.omslab.common.model.cmd.OrdType.MARKET).price(null)));
        applied(created);
        String m = ack(((CommandDispatch.Applied) created).orderId());

        assertRefused(dispatch(replaceRequest(m, null, "172")), "no price");
        applied(dispatch(replaceRequest(m, "90", null)));
    }

    /** SPEC-0178 AC-4: a placed market order's price keeps to its client's limit. */
    @Test
    void aPriceBeyondTheClientsLimitIsRefused() throws Exception {
        String c = createClientOrder("1000");
        String m = ack(placed(c, "400"));
        long version = order(m).getVersion();
        int events = events(m).size();

        MvcResult refused = mockMvc().perform(post("/api/command/execute").contentType(MediaType.APPLICATION_JSON)
                .content("{\"type\":\"OrderReplaceRequestCmd\",\"commandId\":\"" + UUID.randomUUID() + "\",\"orderId\":\""
                        + m + "\",\"price\":170.01}")).andReturn();

        String body = refused.getResponse().getContentAsString();
        assertEquals(400, refused.getResponse().getStatus(), body);
        assertTrue(body.contains("price 170.01 is beyond the limit 170 of client order " + c), body);
        assertEquals(version, order(m).getVersion());
        assertEquals(events, events(m).size(), "no event");
        assertNull(order(m).getCancelState());
        assertEquals(0, new BigDecimal("170").compareTo(order(m).getPrice()));

        applied(dispatch(replaceRequest(m, null, "169.50")));
        assertEquals(CancelState.PMOD, order(m).getCancelState());
        assertEquals(0, new BigDecimal("169.50").compareTo(order(m).getPendingPrice()));
    }

    /** SPEC-0178 AC-4: the limit also holds when the client order was created under another root, so it is not the locked one. */
    @Test
    void theLimitHoldsForAClientOrderThatIsNotItsOwnRoot() throws Exception {
        String root = createClientOrder("1000");
        CommandDispatch created = dispatch(new org.omslab.common.model.cmd.OrderCreateCmd().type("OrderCreateCmd")
                .order(newOrder("1000").leg(org.omslab.common.model.cmd.Leg.CLI).rootOrderId(root)));
        applied(created);
        String c = ((CommandDispatch.Applied) created).orderId();
        String m = ack(placed(c, "400"));
        assertEquals(root, order(m).getRootOrderId());

        assertRefused(dispatch(replaceRequest(m, null, "175")), "price 175 is beyond the limit 170 of client order " + c);

        // The client's own price replace: until it is answered, its market orders take no request of their own.
        String m2 = ack(placed(c, "300"));
        applied(dispatch(replaceRequest(c, null, "165")));
        applied(venueReplace(m));
        assertRefused(dispatch(replaceRequest(m, null, "170")), "a cancel or replace is pending on client order " + c);
        applied(venueReplace(m2));
        assertEquals(0, new BigDecimal("165").compareTo(order(c).getPrice()));
        assertRefused(dispatch(replaceRequest(m, null, "170")), "price 170 is beyond the limit 165 of client order " + c);
        applied(dispatch(replaceRequest(m, null, "164")));
    }

    /** SPEC-0178 AC-6. */
    @Test
    void anOrderWithoutAClientTakesAnyPrice() throws Exception {
        for (String price : List.of("0.01", "99999")) {
            String s = ack(createDefaultOrder("100"));

            applied(dispatch(replaceRequest(s, null, price)));

            assertEquals(CancelState.PMOD, order(s).getCancelState());
            assertEquals(0, new BigDecimal(price).compareTo(order(s).getPendingPrice()));
        }
    }

    // ---------------------------------------------------------------------------------------------

    static final String INSTRUMENT = "\"symbol\":\"AAPL\",\"securityId\":\"US0378331005\",";

    /** A standalone market order of 100 at 170, acknowledged and filled for {@code filled}. */
    String filledStandalone(String filled) throws Exception {
        String s = createDefaultOrder("100");
        applied(dispatch(new org.omslab.common.model.cmd.OrderAcceptCmd().orderId(s).type("OrderAcceptCmd")));
        assertEquals(201, postFill(s + "-F1", s, filled, null, "170", INSTRUMENT));
        return s;
    }

    static OrderReplaceRequestCmd replaceRequest(String orderId, String qty, String price) {
        return new OrderReplaceRequestCmd().type("OrderReplaceRequestCmd").orderId(orderId)
                .orderQty(qty != null ? new BigDecimal(qty) : null)
                .price(price != null ? new BigDecimal(price) : null);
    }

    static void applied(CommandDispatch outcome) {
        assertTrue(outcome instanceof CommandDispatch.Applied, outcome.toString());
    }

    static void assertRefused(CommandDispatch outcome, String reasonPart) {
        assertTrue(outcome instanceof CommandDispatch.Refused refused && refused.reason().contains(reasonPart),
                outcome.toString());
    }

    OrderEvent last(String orderId) {
        List<OrderEvent> events = events(orderId);
        return events.get(events.size() - 1);
    }
}
