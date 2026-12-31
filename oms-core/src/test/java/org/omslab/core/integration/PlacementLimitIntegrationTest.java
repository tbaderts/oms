package org.omslab.core.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import org.omslab.common.model.Order;
import org.omslab.common.model.cmd.Leg;
import org.omslab.common.model.cmd.OrdType;
import org.omslab.common.model.cmd.OrderCreateCmd;
import org.omslab.common.model.cmd.Side;
import org.omslab.core.service.command.CommandDispatch;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MvcResult;

import com.jayway.jsonpath.JsonPath;

/** SPEC-0178: a placement may not go to the market at a price that is worse for the client than its limit. */
class PlacementLimitIntegrationTest extends AbstractOrderTreeIntegrationTest {

    @Autowired JdbcTemplate jdbc;

    /** AC-1. */
    @Test
    void aBuyAboveTheLimitIsRefused() throws Exception {
        String c = clientOrder(Side.BUY, OrdType.LIMIT, "170");

        assertRefusedWithoutATrace(c, null, "170.01", "price 170.01 is beyond the limit 170 of client order " + c);
    }

    /** AC-2. */
    @Test
    void aSellBelowTheLimitIsRefusedAndAboveItIsPlaced() throws Exception {
        for (Side side : List.of(Side.SELL, Side.SELL_SHORT)) {
            String c = clientOrder(side, OrdType.LIMIT, "170");

            assertRefusedWithoutATrace(c, null, "169.99", "price 169.99 is beyond the limit 170 of client order " + c);
            assertPrice("170.01", placedOverRest(c, null, "170.01"));
        }
    }

    /** AC-3. */
    @Test
    void theLimitABetterPriceAndNoPriceArePlaced() throws Exception {
        String c = clientOrder(Side.BUY, OrdType.LIMIT, "170");

        assertPrice("170", placedOverRest(c, null, "170"));
        assertPrice("169.99", placedOverRest(c, null, "169.99"));
        assertPrice("170", placedOverRest(c, null, null));
    }

    /** AC-5. */
    @Test
    void aTypeWithoutALimitIsRefusedForALimitOrder() throws Exception {
        String c = clientOrder(Side.BUY, OrdType.LIMIT, "170");

        for (OrdType type : List.of(OrdType.MARKET, OrdType.STOP, OrdType.MARKET_ON_CLOSE)) {
            assertRefusedWithoutATrace(c, type, null,
                    "a " + type + " order has no limit, and client order " + c + " has a limit of 170");
        }
        assertRefusedWithoutATrace(c, OrdType.MARKET, "169", "a MARKET order has no limit");
    }

    /** AC-6. */
    @Test
    void aClientOrderWithoutALimitTakesAnyPrice() throws Exception {
        String c = clientOrder(Side.BUY, OrdType.MARKET, null);

        assertPrice("0.01", placedOverRest(c, OrdType.LIMIT, "0.01"));
        assertPrice("99999", placedOverRest(c, OrdType.LIMIT, "99999"));
    }

    /** AC-8: a repeat is a duplicate whatever the limit is now, and the limit in force is the one that counts. */
    @Test
    void aRepeatIsADuplicateAndANewOneMeetsTheNewLimit() throws Exception {
        String c = clientOrder(Side.BUY, OrdType.LIMIT, "170");
        String commandId = "PLACE-" + UUID.randomUUID();
        MvcResult first = postPlace(c, null, "170", commandId);
        assertEquals(201, first.getResponse().getStatus(), first.getResponse().getContentAsString());
        String m = ack(JsonPath.read(first.getResponse().getContentAsString(), "$.id"));
        appliedOk(requestReplace(c, null, "169"));
        appliedOk(venueReplace(m));
        assertEquals(0, new BigDecimal("169").compareTo(order(c).getPrice()), "the client's new limit is in force");

        assertProblem(postPlace(c, null, "170", commandId), 409, "urn:oms:error:duplicate-command", "");
        assertRefusedWithoutATrace(c, null, "170", "price 170 is beyond the limit 169 of client order " + c);
    }

    // ---------------------------------------------------------------------------------------------

    private String clientOrder(Side side, OrdType ordType, String price) {
        CommandDispatch outcome = dispatch(new OrderCreateCmd().type("OrderCreateCmd").order(newOrder("1000").leg(Leg.CLI)
                .side(side).ordType(ordType).price(price != null ? new BigDecimal(price) : null)));
        assertTrue(outcome instanceof CommandDispatch.Applied, "client order created: " + outcome);
        return ((CommandDispatch.Applied) outcome).orderId();
    }

    /** Refused with 400 and this reason; no order, event or outbox row is written and the client order is unchanged. */
    private void assertRefusedWithoutATrace(String clientId, OrdType ordType, String price, String reason) throws Exception {
        Order before = order(clientId);
        List<Long> rows = rows(clientId);

        MvcResult result = postPlace(clientId, ordType, price, UUID.randomUUID().toString());

        assertProblem(result, 400, "urn:oms:error:placement-refused", reason);
        assertEquals(rows, rows(clientId), "no order, event or outbox row");
        assertEquals(before.getVersion(), order(clientId).getVersion());
        assertEquals(0, before.getPlaceQty().compareTo(order(clientId).getPlaceQty()));
    }

    /** Orders of the tree, their events, and the number of the last outbox row: the relay deletes the rows it sends. */
    private List<Long> rows(String clientId) {
        return List.of(
                jdbc.queryForObject("select count(*) from orders where root_order_id = ?", Long.class, clientId),
                jdbc.queryForObject("select count(*) from order_events e join orders o on o.order_id = e.order_id"
                        + " where o.root_order_id = ?", Long.class, clientId),
                jdbc.queryForObject("select last_value from outbox_seq", Long.class));
    }

    private String placedOverRest(String clientId, OrdType ordType, String price) throws Exception {
        MvcResult result = postPlace(clientId, ordType, price, UUID.randomUUID().toString());
        assertEquals(201, result.getResponse().getStatus(), result.getResponse().getContentAsString());
        return JsonPath.read(result.getResponse().getContentAsString(), "$.id");
    }

    private void assertPrice(String expected, String orderId) {
        assertEquals(0, new BigDecimal(expected).compareTo(order(orderId).getPrice()), orderId + " price " + order(orderId).getPrice());
    }

    private static void assertProblem(MvcResult result, int status, String type, String detailPart) throws Exception {
        String body = result.getResponse().getContentAsString();
        assertEquals(status, result.getResponse().getStatus(), body);
        assertEquals(type, JsonPath.read(body, "$.type"));
        assertTrue(((String) JsonPath.read(body, "$.detail")).contains(detailPart), body);
    }

    private MvcResult postPlace(String clientId, OrdType ordType, String price, String commandId) throws Exception {
        return mockMvc().perform(post("/api/command/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"OrderPlaceCmd\",\"commandId\":\"" + commandId + "\",\"orderId\":\""
                                + clientId + "\",\"orderQty\":100"
                                + (ordType != null ? ",\"ordType\":\"" + ordType + "\"" : "")
                                + (price != null ? ",\"price\":" + price : "") + "}"))
                .andReturn();
    }
}
