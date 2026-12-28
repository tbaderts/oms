package org.example.oms.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.UUID;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.example.common.model.Leg;
import org.example.common.model.OrdType;
import org.example.common.model.Order;
import org.example.common.model.Side;
import org.example.common.model.State;
import org.example.common.model.TimeInForce;
import org.example.common.model.msg.OrderMessage;
import org.example.oms.model.Event;
import org.example.oms.model.OrderEvent;
import org.example.oms.service.command.CommandDispatch;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MvcResult;

import com.jayway.jsonpath.JsonPath;

/** SPEC-0022 AC-3 to AC-5: placing a market order from a client order. */
class OrderPlaceIntegrationTest extends AbstractOrderTreeIntegrationTest {

    @Autowired JdbcTemplate jdbc;

    /** AC-3. */
    @Test
    void placesMarketOrderAndRaisesPlaceQty() throws Exception {
        String clientId = createClientOrder("1000");
        Order client = order(clientId);

        MvcResult result = postPlace(clientId, "400", UUID.randomUUID().toString());

        assertEquals(201, result.getResponse().getStatus(), result.getResponse().getContentAsString());
        String marketId = JsonPath.read(result.getResponse().getContentAsString(), "$.id");
        Order market = order(marketId);
        assertEquals(Leg.MKT, market.getLeg());
        assertEquals(clientId, market.getParentOrderId());
        assertEquals(clientId, market.getRootOrderId());
        assertEquals(0, new BigDecimal("400").compareTo(market.getOrderQty()));
        assertEquals(State.UNACK, market.getState(), "sent to the venue");
        assertEquals(Side.BUY, market.getSide());
        assertEquals("AAPL", market.getSymbol());
        assertEquals("US0378331005", market.getSecurityId());
        assertEquals("ACC-TREE", market.getAccount());
        assertEquals(SESSION, market.getSessionId());
        assertEquals(OrdType.LIMIT, market.getOrdType());
        assertEquals(0, new BigDecimal("170").compareTo(market.getPrice()));
        assertEquals(TimeInForce.DAY, market.getTimeInForce());
        assertEquals(client.getClOrdId() + "-1", market.getClOrdId());

        Order placed = order(clientId);
        assertEquals(0, new BigDecimal("400").compareTo(placed.getPlaceQty()));
        assertEquals(State.LIVE, placed.getState());

        List<OrderEvent> marketEvents = events(marketId);
        assertEquals(Event.NEW_ORDER, marketEvents.get(0).getEvent());
        assertEquals(clientId, marketEvents.get(0).getRootOrderId());
        OrderEvent place = events(clientId).get(1);
        assertEquals(Event.PLACE, place.getEvent());
        assertEquals(marketId, place.getCausedByOrderId());
        assertEquals(marketEvents.get(0).getVersion(), place.getCausedByVersion());
        assertEquals(clientId, place.getRootOrderId());
        assertEquals(place.getVersion(), ((Number) JsonPath.read(result.getResponse().getContentAsString(), "$.eventVersion")).longValue(),
                "the result's version is the client order's PLACE");

        ConsumerRecord<Object, Object> marketRecord = awaitOrderRecord(marketId, m -> true);
        assertEquals(clientId, marketRecord.key(), "a tree's messages share its root's key");
        assertEquals("MKT", ((OrderMessage) marketRecord.value()).getLeg());
        ConsumerRecord<Object, Object> clientRecord = awaitOrderRecord(clientId,
                m -> m.getPlaceQty() != null && m.getPlaceQty().compareTo(new BigDecimal("400")) == 0);
        assertEquals(clientId, clientRecord.key());
    }

    /** AC-3: the command may set the market order's type, price, time in force and venue. */
    @Test
    void appliesOverridesFromTheCommand() {
        // A client order without a limit takes any type and price (SPEC-0178).
        CommandDispatch created = dispatch(new org.example.common.model.cmd.OrderCreateCmd().type("OrderCreateCmd")
                .order(newOrder("1000").leg(org.example.common.model.cmd.Leg.CLI)
                        .ordType(org.example.common.model.cmd.OrdType.MARKET).price(null)));
        String clientId = ((CommandDispatch.Applied) created).orderId();

        CommandDispatch outcome = dispatch(placeCmd(clientId, "100")
                .ordType(org.example.common.model.cmd.OrdType.LIMIT)
                .price(new BigDecimal("171.5"))
                .timeInForce(org.example.common.model.cmd.TimeInForce.IMMEDIATE_OR_CANCEL)
                .exDestination("XSIM"));

        assertTrue(outcome instanceof CommandDispatch.Applied, outcome.toString());
        Order market = order(((CommandDispatch.Applied) outcome).resultId());
        assertEquals(OrdType.LIMIT, market.getOrdType());
        assertEquals(0, new BigDecimal("171.5").compareTo(market.getPrice()));
        assertEquals(TimeInForce.IMMEDIATE_OR_CANCEL, market.getTimeInForce());
        assertEquals("XSIM", market.getExDestination());
    }

    /**
     * SPEC-0089 AC-6: a market order without its own time in force carries its client order's expire
     * time; with one (IOC under a DAY client, DAY under a GTD client), that time in force's while it
     * is the earlier (SPEC-0093 AC-7).
     */
    @Test
    void marketOrderExpireTimeFollowsItsTimeInForce() {
        String clientId = createClientOrder("1000");
        java.time.Instant clientExpiry = order(clientId).getExpireTime();
        assertTrue(clientExpiry != null, "every client order carries an expire time");

        CommandDispatch inherited = dispatch(placeCmd(clientId, "100"));
        CommandDispatch ioc = dispatch(placeCmd(clientId, "100")
                .timeInForce(org.example.common.model.cmd.TimeInForce.IMMEDIATE_OR_CANCEL));

        assertTrue(inherited instanceof CommandDispatch.Applied, inherited.toString());
        assertEquals(clientExpiry, order(((CommandDispatch.Applied) inherited).resultId()).getExpireTime());
        assertTrue(ioc instanceof CommandDispatch.Applied, ioc.toString());
        Order iocMarket = order(((CommandDispatch.Applied) ioc).resultId());
        assertEquals(TimeInForce.IMMEDIATE_OR_CANCEL, iocMarket.getTimeInForce());
        assertEquals(earlier(expireTimePolicy.nextCutoff(iocMarket.getOrderReceivedTime()), clientExpiry), iocMarket.getExpireTime());

        // A DAY market order under a GTD client ten days out gets the DAY cutoff, not the client's expiry.
        java.time.Instant gtdClientExpiry = java.time.Instant.now().plus(java.time.Duration.ofDays(10))
                .truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        String gtdClientId = gtdClientOrder(gtdClientExpiry);
        CommandDispatch day = dispatch(placeCmd(gtdClientId, "100")
                .timeInForce(org.example.common.model.cmd.TimeInForce.DAY));
        assertTrue(day instanceof CommandDispatch.Applied, day.toString());
        Order dayMarket = order(((CommandDispatch.Applied) day).resultId());
        assertEquals(TimeInForce.DAY, dayMarket.getTimeInForce());
        assertEquals(expireTimePolicy.nextCutoff(dayMarket.getOrderReceivedTime()), dayMarket.getExpireTime());
        assertTrue(dayMarket.getExpireTime().isBefore(gtdClientExpiry));
    }

    /**
     * SPEC-0093 AC-7: a market order never outlives its client order. Its own time in force is capped at
     * the client's expire time, a GTD one takes it, and a placement under a client order already due is
     * refused without a market order.
     */
    @Test
    void marketOrderExpiresNoLaterThanItsClientOrder() {
        java.time.Instant clientExpiry = java.time.Instant.now().plusSeconds(60).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        String clientId = gtdClientOrder(clientExpiry);

        CommandDispatch day = dispatch(placeCmd(clientId, "100").timeInForce(org.example.common.model.cmd.TimeInForce.DAY));
        CommandDispatch gtd = dispatch(placeCmd(clientId, "100").timeInForce(org.example.common.model.cmd.TimeInForce.GOOD_TILL_DATE));

        assertTrue(day instanceof CommandDispatch.Applied, day.toString());
        Order dayMarket = order(((CommandDispatch.Applied) day).resultId());
        assertEquals(earlier(expireTimePolicy.nextCutoff(dayMarket.getOrderReceivedTime()), clientExpiry), dayMarket.getExpireTime());
        assertTrue(gtd instanceof CommandDispatch.Applied, gtd.toString());
        assertEquals(clientExpiry, order(((CommandDispatch.Applied) gtd).resultId()).getExpireTime());

        // The client order is due (not yet expired by the poll): a market order would expire at once.
        jdbc.update("update orders set expire_time = ? where order_id = ?",
                java.sql.Timestamp.from(java.time.Instant.now().minusSeconds(1)), clientId);
        BigDecimal placeQty = order(clientId).getPlaceQty();
        long orders = orderCount();

        CommandDispatch refused = dispatch(placeCmd(clientId, "100").timeInForce(org.example.common.model.cmd.TimeInForce.DAY));

        assertTrue(refused instanceof CommandDispatch.Refused, refused.toString());
        assertTrue(refused.message().contains("expireTime"), refused.message());
        assertEquals(orders, orderCount(), "no market order created");
        assertEquals(0, placeQty.compareTo(order(clientId).getPlaceQty()));
    }

    /** SPEC-0093 AC-4: a placement with GOOD_TILL_CANCEL is refused like a create. */
    @Test
    void placementWithGoodTillCancelIsRefused() {
        String clientId = createClientOrder("1000");
        long orders = orderCount();

        CommandDispatch gtc = dispatch(placeCmd(clientId, "100")
                .timeInForce(org.example.common.model.cmd.TimeInForce.GOOD_TILL_CANCEL));

        assertTrue(gtc instanceof CommandDispatch.Refused, gtc.toString());
        assertTrue(gtc.message().contains(org.example.oms.service.command.tasks.ValidateOrderTask.GTC_NOT_SUPPORTED), gtc.message());
        assertEquals(orders, orderCount(), "no market order created");
        BigDecimal placeQty = order(clientId).getPlaceQty();
        assertTrue(placeQty == null || placeQty.signum() == 0, "nothing placed: " + placeQty);

        // Nor inherited from a GTC client order left from before (review finding 3).
        jdbc.update("update orders set time_in_force = 'GOOD_TILL_CANCEL' where order_id = ?", clientId);
        CommandDispatch inherited = dispatch(placeCmd(clientId, "100"));
        assertTrue(inherited instanceof CommandDispatch.Refused, inherited.toString());
        assertTrue(inherited.message().contains(org.example.oms.service.command.tasks.ValidateOrderTask.GTC_NOT_SUPPORTED), inherited.message());
        assertEquals(orders, orderCount(), "no market order created");
    }

    @Autowired org.example.oms.service.endofday.ExpireTimePolicy expireTimePolicy;

    private static java.time.Instant earlier(java.time.Instant a, java.time.Instant b) {
        return a.isBefore(b) ? a : b;
    }

    private String gtdClientOrder(java.time.Instant expireTime) {
        CommandDispatch outcome = dispatch(new org.example.common.model.cmd.OrderCreateCmd().type("OrderCreateCmd")
                .order(newOrder("1000").leg(org.example.common.model.cmd.Leg.CLI)
                        .timeInForce(org.example.common.model.cmd.TimeInForce.GOOD_TILL_DATE)
                        .expireTime(expireTime.atOffset(java.time.ZoneOffset.UTC))));
        assertTrue(outcome instanceof CommandDispatch.Applied, outcome.toString());
        return ((CommandDispatch.Applied) outcome).orderId();
    }

    /** AC-4. */
    @Test
    void refusesOverPlacement() throws Exception {
        String clientId = createClientOrder("1000");
        placed(clientId, "500");
        placed(clientId, "300");
        long version = order(clientId).getTxNr();
        long orders = orderCount();

        MvcResult result = postPlace(clientId, "300", UUID.randomUUID().toString());

        assertProblem(result, 400, "urn:oms:error:placement-refused", "unplaced quantity 200");
        assertEquals(0, new BigDecimal("800").compareTo(order(clientId).getPlaceQty()));
        assertEquals(version, order(clientId).getTxNr());
        assertEquals(orders, orderCount(), "no market order created");

        // The same through Kafka: REFUSED in the command log.
        String commandId = "PLACE-KAFKA-" + UUID.randomUUID();
        send(clientId, new org.example.common.model.msg.OrderPlaceCmd(
                TestCommands.header(commandId), clientId, new BigDecimal("300").setScale(8, RoundingMode.UNNECESSARY),
                null, null, null, null));
        awaitUntil(() -> "REFUSED".equals(outcome(commandId)), commandId + " refused");
        assertEquals(0, new BigDecimal("800").compareTo(order(clientId).getPlaceQty()));
    }

    /** AC-4. */
    @Test
    void refusesNonPositiveQuantity() throws Exception {
        String clientId = createClientOrder("1000");
        long version = order(clientId).getTxNr();
        long orders = orderCount();

        for (String qty : List.of("0", "-5")) {
            MvcResult result = postPlace(clientId, qty, UUID.randomUUID().toString());
            assertProblem(result, 400, "urn:oms:error:placement-refused", "orderQty must be positive");
        }
        String commandId = "PLACE-ZERO-" + UUID.randomUUID();
        send(clientId, new org.example.common.model.msg.OrderPlaceCmd(
                TestCommands.header(commandId), clientId, BigDecimal.ZERO.setScale(8), null, null, null, null));
        awaitUntil(() -> "REFUSED".equals(outcome(commandId)), commandId + " refused");

        assertEquals(0, BigDecimal.ZERO.compareTo(order(clientId).getPlaceQty()));
        assertEquals(version, order(clientId).getTxNr());
        assertEquals(orders, orderCount(), "no market order created");
    }

    /** SPEC-0102 AC-6: a placement carrying a non-positive price is refused; nothing is placed. */
    @Test
    void refusesNonPositivePlacementPrice() throws Exception {
        String clientId = createClientOrder("1000");
        long version = order(clientId).getTxNr();

        for (String price : List.of("0", "-1")) {
            MvcResult result = mockMvc().perform(post("/api/command/execute")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"type\":\"OrderPlaceCmd\",\"commandId\":\"" + UUID.randomUUID() + "\",\"orderId\":\""
                                    + clientId + "\",\"orderQty\":100,\"price\":" + price + "}"))
                    .andReturn();
            assertProblem(result, 400, "urn:oms:error:placement-refused", "price must be positive");
        }

        assertEquals(0, BigDecimal.ZERO.compareTo(order(clientId).getPlaceQty()));
        assertEquals(version, order(clientId).getTxNr());
        assertEquals(0, children(clientId), "no market order created");
    }

    /** AC-5. */
    @Test
    void refusesUnknownMarketAndFinishedTargets() throws Exception {
        assertProblem(postPlace("ORD-NO-SUCH", "100", UUID.randomUUID().toString()), 404, "urn:oms:error:not-found", "ORD-NO-SUCH");

        String standalone = createDefaultOrder("100");
        MvcResult onMarket = postPlace(standalone, "10", UUID.randomUUID().toString());
        assertProblem(onMarket, 400, "urn:oms:error:placement-refused", "is a market order");

        for (State finished : List.of(State.FILLED, State.CXL, State.EXP, State.CLOSED)) {
            String clientId = createClientOrder("1000");
            jdbc.update("update orders set state = ? where order_id = ?", finished.name(), clientId);
            long orders = orderCount();

            MvcResult result = postPlace(clientId, "100", UUID.randomUUID().toString());

            assertProblem(result, 400, "urn:oms:error:placement-refused", "is " + finished.name());
            assertEquals(orders, orderCount(), finished + ": nothing created");
        }
    }

    /** AC-5: a redelivered placement creates no second market order. */
    @Test
    void duplicatePlacementCreatesOneChild() throws Exception {
        String clientId = createClientOrder("1000");
        String commandId = "PLACE-DUP-" + UUID.randomUUID();

        assertEquals(201, postPlace(clientId, "100", commandId).getResponse().getStatus());
        assertEquals(409, postPlace(clientId, "100", commandId).getResponse().getStatus());

        assertEquals(1, children(clientId));
        assertEquals(0, new BigDecimal("100").compareTo(order(clientId).getPlaceQty()));

        // A redelivery after the first placement used up the whole quantity is still a duplicate, not a
        // refusal for over-placement (design D15).
        String full = createClientOrder("100");
        String fullId = "PLACE-FULL-" + UUID.randomUUID();
        assertEquals(201, postPlace(full, "100", fullId).getResponse().getStatus());
        assertEquals(409, postPlace(full, "100", fullId).getResponse().getStatus());
        assertEquals(1, children(full));
    }

    /** Design D16: a market order's clOrdId skips a suffix another order of the session already holds. */
    @Test
    void childClOrdIdSkipsTakenIds() {
        String clientId = createClientOrder("1000");
        String clOrdId = order(clientId).getClOrdId();
        dispatch(new org.example.common.model.cmd.OrderCreateCmd().type("OrderCreateCmd")
                .order(newOrder("10").clOrdId(clOrdId + "-1")));

        String marketId = placed(clientId, "100");

        assertEquals(clOrdId + "-2", order(marketId).getClOrdId());
        assertEquals(clOrdId + "-3", order(placed(clientId, "100")).getClOrdId());
    }

    private static void assertProblem(MvcResult result, int status, String type, String detailPart) throws Exception {
        String body = result.getResponse().getContentAsString();
        assertEquals(status, result.getResponse().getStatus(), body);
        assertTrue(result.getResponse().getContentType().startsWith("application/problem+json"),
                () -> "content type " + result.getResponse().getContentType());
        assertEquals(type, JsonPath.read(body, "$.type"));
        assertTrue(((String) JsonPath.read(body, "$.detail")).contains(detailPart), body);
    }

    private MvcResult postPlace(String clientId, String qty, String commandId) throws Exception {
        return mockMvc().perform(post("/api/command/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"OrderPlaceCmd\",\"commandId\":\"" + commandId + "\",\"orderId\":\""
                                + clientId + "\",\"orderQty\":" + qty + "}"))
                .andReturn();
    }

    private long orderCount() {
        return jdbc.queryForObject("select count(*) from orders", Long.class);
    }

    private long children(String clientId) {
        return jdbc.queryForObject("select count(*) from orders where parent_order_id = ?", Long.class, clientId);
    }

    private String outcome(String commandId) {
        List<String> outcomes = jdbc.queryForList(
                "select outcome from command_log where command_id = ? order by id desc", String.class, commandId);
        return outcomes.isEmpty() ? null : outcomes.get(0);
    }
}
