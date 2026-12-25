package org.example.oms.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.example.common.model.Order;
import org.example.common.model.State;
import org.example.common.model.cmd.OrderAcceptCmd;
import org.example.common.model.cmd.OrderCancelCmd;
import org.example.common.model.cmd.OrderExpireCmd;
import org.example.common.model.cmd.OrderRejectCmd;
import org.example.oms.model.Event;
import org.example.oms.model.OrderEvent;
import org.example.oms.service.OrderReplayService;
import org.example.oms.service.command.CommandDispatch;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/** SPEC-0022 AC-6 to AC-8 and AC-11: a market order's changes ripple to its client order. */
class OrderTreeRippleIntegrationTest extends AbstractOrderTreeIntegrationTest {

    private static final String INSTRUMENT = "\"symbol\":\"AAPL\",\"securityId\":\"US0378331005\",";

    @Autowired JdbcTemplate jdbc;
    @Autowired OrderReplayService replay;
    @Autowired org.example.oms.projection.ProjectionRebuilder projectionRebuilder;

    /** AC-6. */
    @Test
    void fillsRippleToClientWithWeightedAvgPx() throws Exception {
        String client = createClientOrder("1000");
        String m1 = live(placed(client, "400"));
        String m2 = live(placed(client, "600"));

        fill(m1 + "-F1", m1, "100", "170");

        Order afterFirst = order(client);
        assertEquals(0, new BigDecimal("100").compareTo(afterFirst.getCumQty()));
        assertEquals(0, new BigDecimal("900").compareTo(afterFirst.getLeavesQty()));
        assertEquals(0, new BigDecimal("170").compareTo(afterFirst.getAvgPx()));
        assertEquals(State.LIVE, afterFirst.getState());
        assertEquals(0, new BigDecimal("100").compareTo(order(m1).getCumQty()));
        OrderEvent partial = last(client);
        assertEquals(Event.PARTIAL_FILL, partial.getEvent());
        assertEquals(m1, partial.getCausedByOrderId());
        assertEquals(last(m1).getVersion(), partial.getCausedByVersion(), "caused by the market order's fill event");
        assertEquals(m1 + "-F1", last(m1).getExecId());

        fill(m2 + "-F1", m2, "600", "171");
        fill(m1 + "-F2", m1, "300", "172");

        Order filled = order(client);
        assertEquals(0, new BigDecimal("1000").compareTo(filled.getCumQty()));
        assertEquals(0, BigDecimal.ZERO.compareTo(filled.getLeavesQty()));
        assertEquals(0, new BigDecimal("171.2").compareTo(filled.getAvgPx()), "(100x170 + 600x171 + 300x172) / 1000");
        assertEquals(State.FILLED, filled.getState());
        assertEquals(Event.FILL, last(client).getEvent());

        assertEquals(0, count("select count(*) from executions where order_id = ?", client), "a client order has no executions");
        assertEquals(3, count("select count(*) from executions where root_order_id = ?", client));
        assertEquals(0, count("select count(*) from order_execution_projection where order_id = ?", client),
                "only the market orders' fills are projected and published");
        List<Map<String, Object>> projected = jdbc.queryForList(
                "select root_order_id, leg from order_execution_projection where order_id = ?", m1);
        assertEquals(2, projected.size());
        projected.forEach(row -> {
            assertEquals(client, row.get("root_order_id"));
            assertEquals("MKT", row.get("leg"));
        });

        // A rebuild reproduces the market orders' rows and skips the client order's fill events, which
        // record its market orders' fills and have no execution of their own.
        projectionRebuilder.rebuild("order_execution");
        assertEquals(0, count("select count(*) from order_execution_projection where order_id = ?", client));
        assertEquals(2, count("select count(*) from order_execution_projection where order_id = ?", m1));

        // On the topic: one OrderExecution per market order fill, none for the client order.
        List<org.example.common.model.msg.OrderExecution> published = orderExecutions(List.of(client, m1, m2), 3);
        assertEquals(3, published.size(), published.toString());
        for (var execution : published) {
            assertTrue(List.of(m1, m2).contains(execution.getOrderId()), "only market orders: " + execution.getOrderId());
            assertEquals(client, execution.getRootOrderId());
            assertEquals("MKT", execution.getLeg());
        }
    }

    /** SPEC-0143 AC-5. */
    @Test
    void clientNotionalIsTheSumOfItsMarketOrdersFills() throws Exception {
        String client = createClientOrder("1000");
        String m1 = live(placed(client, "400"));
        String m2 = live(placed(client, "600"));

        fill(m1 + "-F1", m1, "100", "170");
        fill(m2 + "-F1", m2, "600", "171");
        fill(m1 + "-F2", m1, "77", "172.33");

        Order after = order(client);
        BigDecimal treeSum = executionRepository.sumNotionalByRootOrderId(client);
        assertEquals(0, new BigDecimal("132869.41").compareTo(after.getNotional()), "17,000 + 102,600 + 13,269.41");
        assertEquals(0, treeSum.compareTo(after.getNotional()));
        assertEquals(0, order(m1).getNotional().add(order(m2).getNotional()).compareTo(after.getNotional()));
        assertEquals(0, treeSum.divide(new BigDecimal("777"), 8, java.math.RoundingMode.HALF_EVEN).compareTo(after.getAvgPx()));
    }

    /** AC-7. */
    @Test
    void venueRejectReturnsPlacedQuantity() {
        String client = createClientOrder("1000");
        String m1 = placed(client, "400");
        live(placed(client, "600"));
        assertEquals(0, new BigDecimal("1000").compareTo(order(client).getPlaceQty()));

        applied(dispatch(new OrderRejectCmd().type("OrderRejectCmd").orderId(m1).text("No liquidity")));

        assertEquals(State.REJ, order(m1).getState());
        Order after = order(client);
        assertEquals(0, new BigDecimal("600").compareTo(after.getPlaceQty()));
        assertEquals(State.LIVE, after.getState());
        OrderEvent childRej = last(client);
        assertEquals(Event.CHILD_REJ, childRej.getEvent());
        assertEquals(m1, childRej.getCausedByOrderId());
        assertEquals(Event.REJ, eventAt(m1, childRej.getCausedByVersion()).getEvent());
    }

    /** AC-8. */
    @Test
    void cancelReturnsOpenQuantity() throws Exception {
        String client = createClientOrder("1000");
        String m1 = live(placed(client, "400"));
        fill(m1 + "-F1", m1, "100", "170");

        applied(dispatch(new OrderCancelCmd().type("OrderCancelCmd").orderId(m1)));

        Order after = order(client);
        assertEquals(0, new BigDecimal("100").compareTo(after.getPlaceQty()), "400 placed, 300 of it returned");
        assertEquals(0, new BigDecimal("100").compareTo(after.getCumQty()), "the fill stays");
        assertEquals(State.LIVE, after.getState());
        assertEquals(Event.CHILD_CXL, last(client).getEvent());
        assertEquals(m1, last(client).getCausedByOrderId());
    }

    /** AC-8: the expiry end of day dispatches for a market order. */
    @Test
    void expiryReturnsOpenQuantity() {
        String client = createClientOrder("1000");
        String m1 = live(placed(client, "250"));

        applied(dispatch(new OrderExpireCmd().type("OrderExpireCmd").orderId(m1).text("End of day")));

        assertEquals(State.EXP, order(m1).getState());
        assertEquals(0, BigDecimal.ZERO.compareTo(order(client).getPlaceQty()));
        assertEquals(Event.CHILD_EXP, last(client).getEvent());
    }

    /** AC-8: a cancel after the market order's own cancel request ripples the same way. */
    @Test
    void cancelAfterRequestReturnsOpenQuantity() throws Exception {
        String client = createClientOrder("1000");
        String m1 = live(placed(client, "400"));
        fill(m1 + "-F1", m1, "100", "170");
        applied(dispatch(new org.example.common.model.cmd.OrderCancelRequestCmd()
                .type("OrderCancelRequestCmd").orderId(m1)));
        assertEquals(org.example.common.model.CancelState.PCXL, order(m1).getCancelState());

        applied(dispatch(new OrderCancelCmd().type("OrderCancelCmd").orderId(m1)));

        assertEquals(0, new BigDecimal("100").compareTo(order(client).getPlaceQty()));
        assertEquals(Event.CHILD_CXL, last(client).getEvent());
    }

    /**
     * AC-8 through end of day, as it really runs: the client order expires before its market orders
     * (lower id), then their expiry returns their open quantity. The finished client order keeps nothing
     * open (design D13), and end of day closes the tree.
     */
    @Test
    void endOfDayExpiresTheTreeAndKeepsTheClientFinished() throws Exception {
        String client = createClientOrder("1000");
        String m1 = live(placed(client, "400"));
        fill(m1 + "-F1", m1, "100", "170");
        // A DAY order expires at the end of day after it was received (SPEC-0089): run that one.
        java.time.Instant endOfDay = order(client).getExpireTime();
        assertEquals(endOfDay, order(m1).getExpireTime(), "the market order takes the client's expire time");

        endOfDayService.run(endOfDay);

        Order after = order(client);
        assertEquals(State.CLOSED, after.getState());
        assertEquals(0, BigDecimal.ZERO.compareTo(after.getLeavesQty()), "a finished client order keeps nothing open");
        assertEquals(0, new BigDecimal("100").compareTo(after.getCumQty()));
        assertEquals(0, new BigDecimal("100").compareTo(after.getPlaceQty()), "the market order's open 300 returned");
        assertEquals(State.CLOSED, order(m1).getState());
        List<Event> clientEvents = events(client).stream().map(OrderEvent::getEvent).toList();
        assertTrue(clientEvents.contains(Event.EXP) && clientEvents.contains(Event.CHILD_EXP), clientEvents.toString());
        for (OrderEvent event : events(client)) {
            if (event.getResultingState() == State.EXP || event.getResultingState() == State.CLOSED) {
                assertEquals(0, BigDecimal.ZERO.compareTo(org.example.oms.model.OrderSnapshots.decode(event).getLeavesQty()),
                        event.getEvent() + " v" + event.getVersion() + " reopened the client order");
            }
        }
    }

    /** AC-11. */
    @Test
    void treeHistoryIsOneQueryWithCauses() throws Exception {
        String client = createClientOrder("1000");
        String m1 = live(placed(client, "400"));
        String m2 = placed(client, "300");
        fill(m1 + "-F1", m1, "100", "170");
        applied(dispatch(new OrderRejectCmd().type("OrderRejectCmd").orderId(m2)));
        applied(dispatch(new OrderCancelCmd().type("OrderCancelCmd").orderId(m1)));

        for (String orderId : List.of(client, m1, m2)) {
            for (Map<String, Object> event : apiEvents(orderId)) {
                assertEquals(client, event.get("rootOrderId"), orderId + " v" + event.get("version"));
            }
        }
        List<Map<String, Object>> clientEvents = apiEvents(client);
        for (Map<String, Object> event : clientEvents) {
            if (!"NEW_ORDER".equals(event.get("event"))) {
                String cause = (String) event.get("causedByOrderId");
                long causeVersion = ((Number) event.get("causedByVersion")).longValue();
                assertTrue(List.of(m1, m2).contains(cause), event.toString());
                assertEquals(client, eventAt(cause, causeVersion).getRootOrderId());
            }
        }
        assertEquals(List.of("NEW_ORDER", "PLACE", "PLACE", "PARTIAL_FILL", "CHILD_REJ", "CHILD_CXL"),
                clientEvents.stream().map(e -> e.get("event")).toList());

        // Replay gives the order as stored: the event log and the orders row agree.
        for (String orderId : List.of(client, m1, m2)) {
            Order replayed = replay.replay(orderId).orElseThrow();
            Order row = order(orderId);
            assertEquals(row.getTxNr(), replayed.getTxNr(), orderId);
            assertEquals(row.getState(), replayed.getState(), orderId);
            assertEquals(0, compare(row.getPlaceQty(), replayed.getPlaceQty()), orderId + " placeQty");
            assertEquals(0, compare(row.getCumQty(), replayed.getCumQty()), orderId + " cumQty");
            assertEquals(0, compare(row.getLeavesQty(), replayed.getLeavesQty()), orderId + " leavesQty");
            assertEquals(0, compare(row.getAvgPx(), replayed.getAvgPx()), orderId + " avgPx");
            assertTrue(replay.isContiguous(orderId), orderId + " has no gaps");
        }

        List<Map<String, Object>> tree = jdbc.queryForList(
                "select id, order_id, version from order_events where root_order_id = ? order by id", client);
        assertEquals(events(client).size() + events(m1).size() + events(m2).size(), tree.size(), "the whole tree");
        assertEquals(client, tree.get(0).get("order_id"), "the client order's NEW_ORDER comes first");
        // In commit order: each order's versions rise along the tree's ids, and a client event comes
        // right after the market order event that caused it.
        Map<Object, Long> lastVersion = new java.util.HashMap<>();
        for (Map<String, Object> row : tree) {
            long version = ((Number) row.get("version")).longValue();
            Long previous = lastVersion.put(row.get("order_id"), version);
            assertTrue(previous == null || previous < version, "versions rise in id order: " + row);
        }
        for (OrderEvent caused : events(client).stream().filter(e -> e.getCausedByOrderId() != null).toList()) {
            OrderEvent cause = eventAt(caused.getCausedByOrderId(), caused.getCausedByVersion());
            assertTrue(cause.getId() < caused.getId(), "the cause is recorded first: " + caused.getEvent());
        }
    }

    // ---------------------------------------------------------------------------------------------

    /** Acknowledges a market order (as the venue would); returns its id. */
    private String live(String marketId) {
        applied(dispatch(new OrderAcceptCmd().orderId(marketId).type("OrderAcceptCmd")));
        return marketId;
    }

    private void fill(String execId, String orderId, String qty, String px) throws Exception {
        assertEquals(201, postFill(execId, orderId, qty, null, px, INSTRUMENT), execId);
    }

    private static void applied(CommandDispatch outcome) {
        assertTrue(outcome instanceof CommandDispatch.Applied, outcome.toString());
    }

    private OrderEvent last(String orderId) {
        List<OrderEvent> events = events(orderId);
        return events.get(events.size() - 1);
    }

    private OrderEvent eventAt(String orderId, long version) {
        return events(orderId).stream().filter(e -> e.getVersion() == version).findFirst().orElseThrow();
    }

    @Autowired org.example.oms.service.endofday.EndOfDayService endOfDayService;

    private static int compare(BigDecimal a, BigDecimal b) {
        if (a == null || b == null) {
            return a == b ? 0 : 1;
        }
        return a.compareTo(b);
    }

    /** The OrderExecution records on the order-executions topic for these orders, once {@code expected} arrived. */
    private List<org.example.common.model.msg.OrderExecution> orderExecutions(List<String> orderIds, int expected) {
        List<org.example.common.model.msg.OrderExecution> found = new java.util.ArrayList<>();
        try (var consumer = consumerFactory.createConsumer(
                "it-" + java.util.UUID.randomUUID(), null, null, TestCommands.avroValues())) {
            consumer.subscribe(List.of("oms_order_executions"));
            long deadline = System.nanoTime() + TIMEOUT.toNanos();
            while (System.nanoTime() < deadline && found.size() < expected) {
                for (var record : consumer.poll(java.time.Duration.ofMillis(200))) {
                    if (record.value() instanceof org.example.common.model.msg.OrderExecution execution
                            && orderIds.contains(execution.getOrderId())) {
                        assertEquals(execution.getRootOrderId(), record.key(), "keyed by the tree's root");
                        found.add(execution);
                    }
                }
            }
            // Anything further would be a record too many: give it a moment to show up.
            for (var record : consumer.poll(java.time.Duration.ofMillis(1000))) {
                if (record.value() instanceof org.example.common.model.msg.OrderExecution execution
                        && orderIds.contains(execution.getOrderId())) {
                    found.add(execution);
                }
            }
        }
        return found;
    }

    private long count(String sql, String orderId) {
        return jdbc.queryForObject(sql, Long.class, orderId);
    }

    private List<Map<String, Object>> apiEvents(String orderId) throws Exception {
        String body = mockMvc().perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/api/query/orders/" + orderId + "/events"))
                .andReturn().getResponse().getContentAsString();
        return com.jayway.jsonpath.JsonPath.read(body, "$");
    }
}
