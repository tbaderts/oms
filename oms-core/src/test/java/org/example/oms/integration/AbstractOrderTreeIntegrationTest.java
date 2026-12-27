package org.example.oms.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.example.common.model.Order;
import org.example.common.model.cmd.Leg;
import org.example.common.model.cmd.OrdType;
import org.example.common.model.cmd.OrderCreateCmd;
import org.example.common.model.cmd.OrderPlaceCmd;
import org.example.common.model.cmd.Side;
import org.example.common.model.cmd.TimeInForce;
import org.example.common.model.msg.OrderMessage;
import org.example.oms.model.OrderEvent;
import org.example.oms.repository.OrderEventRepository;
import org.example.oms.service.command.CommandDispatch;
import org.example.oms.service.command.CommandDispatcher;
import org.example.oms.service.command.CommandOrigin;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.ConsumerFactory;

/**
 * Helpers for the order-tree tests (SPEC-0022): create a client order, place market orders from it,
 * read an order's events, and wait for an order's message on the orders topic.
 */
abstract class AbstractOrderTreeIntegrationTest extends AbstractFillFlowIntegrationTest {

    static final String SESSION = "SES-TREE";

    @Autowired CommandDispatcher dispatcher;
    @Autowired OrderEventRepository orderEventRepository;
    @Autowired ConsumerFactory<Object, Object> consumerFactory;

    /** A LIVE client order (leg CLI) for {@code qty} AAPL at 170; returns its orderId. */
    String createClientOrder(String qty) {
        CommandDispatch outcome = dispatch(new OrderCreateCmd().type("OrderCreateCmd").order(newOrder(qty).leg(Leg.CLI)));
        assertTrue(outcome instanceof CommandDispatch.Applied, "client order created: " + outcome);
        return ((CommandDispatch.Applied) outcome).orderId();
    }

    /** An order created without a leg, as every order was before SPEC-0022; returns its orderId. */
    String createDefaultOrder(String qty) {
        CommandDispatch outcome = dispatch(new OrderCreateCmd().type("OrderCreateCmd").order(newOrder(qty)));
        assertTrue(outcome instanceof CommandDispatch.Applied, "order created: " + outcome);
        return ((CommandDispatch.Applied) outcome).orderId();
    }

    static org.example.common.model.cmd.Order newOrder(String qty) {
        return new org.example.common.model.cmd.Order()
                .clOrdId("CL-" + UUID.randomUUID())
                .sessionId(SESSION)
                .account("ACC-TREE")
                .symbol("AAPL")
                .securityId("US0378331005")
                .side(Side.BUY)
                .ordType(OrdType.LIMIT)
                .price(new BigDecimal("170"))
                .orderQty(new BigDecimal(qty))
                .timeInForce(TimeInForce.DAY);
    }

    /** Places a market order of {@code qty} from client order {@code clientId}, through the dispatcher. */
    CommandDispatch place(String clientId, String qty) {
        return place(clientId, qty, UUID.randomUUID().toString());
    }

    CommandDispatch place(String clientId, String qty, String commandId) {
        return dispatch(placeCmd(clientId, qty).commandId(commandId));
    }

    static OrderPlaceCmd placeCmd(String clientId, String qty) {
        return new OrderPlaceCmd().type("OrderPlaceCmd").orderId(clientId).orderQty(new BigDecimal(qty));
    }

    /** Places a market order and returns its orderId; fails the test when refused. */
    String placed(String clientId, String qty) {
        CommandDispatch outcome = place(clientId, qty);
        assertTrue(outcome instanceof CommandDispatch.Applied, "placed: " + outcome);
        return ((CommandDispatch.Applied) outcome).resultId();
    }

    CommandDispatch dispatch(org.example.common.model.cmd.Command command) {
        return dispatcher.dispatch(command, CommandOrigin.rest(null, Instant.now()));
    }

    Order order(String orderId) {
        return orderRepository.findByOrderId(orderId).orElseThrow();
    }

    List<OrderEvent> events(String orderId) {
        return orderEventRepository.findByOrderIdOrderByVersionAsc(orderId);
    }

    OrderEvent lastEvent(String orderId) {
        List<OrderEvent> events = events(orderId);
        return events.get(events.size() - 1);
    }

    OrderEvent eventOf(String orderId, long version) {
        return events(orderId).stream().filter(e -> e.getVersion() == version).findFirst().orElseThrow();
    }

    // ---- requests and venue answers (SPEC-0023) ----------------------------------------------------

    static final String TREE_INSTRUMENT = "\"symbol\":\"AAPL\",\"securityId\":\"US0378331005\",";

    /** The venue acknowledges a market order. */
    String ack(String marketId) {
        appliedOk(dispatch(new org.example.common.model.cmd.OrderAcceptCmd().orderId(marketId).type("OrderAcceptCmd")));
        return marketId;
    }

    /** The venue fills a market order. */
    void fillMarket(String execId, String orderId, String qty, String px) throws Exception {
        org.junit.jupiter.api.Assertions.assertEquals(201, postFill(execId, orderId, qty, null, px, TREE_INSTRUMENT), execId);
    }

    CommandDispatch cancelRequest(String orderId) {
        return dispatch(new org.example.common.model.cmd.OrderCancelRequestCmd().type("OrderCancelRequestCmd").orderId(orderId));
    }

    CommandDispatch venueCancel(String orderId) {
        return dispatch(new org.example.common.model.cmd.OrderCancelCmd().type("OrderCancelCmd").orderId(orderId));
    }

    /** A venue cancels an order it hasn't acknowledged by acknowledging it first: UNACK → CXL is no transition. */
    CommandDispatch venueCancelAfterAck(String orderId) {
        if (order(orderId).getState() == org.example.common.model.State.UNACK) {
            ack(orderId);
        }
        return venueCancel(orderId);
    }

    CommandDispatch venueCancelReject(String orderId, String text) {
        return dispatch(new org.example.common.model.cmd.OrderCancelRejectCmd().type("OrderCancelRejectCmd").orderId(orderId).text(text));
    }

    CommandDispatch requestReplace(String orderId, String qty, String price) {
        return dispatch(new org.example.common.model.cmd.OrderReplaceRequestCmd().type("OrderReplaceRequestCmd").orderId(orderId)
                .orderQty(qty != null ? new BigDecimal(qty) : null)
                .price(price != null ? new BigDecimal(price) : null));
    }

    CommandDispatch venueReplace(String orderId) {
        return dispatch(new org.example.common.model.cmd.OrderReplaceCmd().type("OrderReplaceCmd").orderId(orderId));
    }

    /** The order rebuilt from its event log equals its stored row, field by field that the tree changes. */
    static void assertReplayEquals(Order row, Order replayed) {
        String id = row.getOrderId();
        org.junit.jupiter.api.Assertions.assertEquals(row.getTxNr(), replayed.getTxNr(), id);
        org.junit.jupiter.api.Assertions.assertEquals(row.getState(), replayed.getState(), id);
        org.junit.jupiter.api.Assertions.assertEquals(row.getCancelState(), replayed.getCancelState(), id);
        for (String field : List.of("orderQty", "cumQty", "leavesQty", "placeQty", "price", "pendingOrderQty", "pendingPrice")) {
            BigDecimal a = decimal(row, field);
            BigDecimal b = decimal(replayed, field);
            assertTrue(a == null ? b == null : b != null && a.compareTo(b) == 0, id + " " + field + ": " + a + " vs " + b);
        }
    }

    private static BigDecimal decimal(Order order, String field) {
        return switch (field) {
            case "orderQty" -> order.getOrderQty();
            case "cumQty" -> order.getCumQty();
            case "leavesQty" -> order.getLeavesQty();
            case "placeQty" -> order.getPlaceQty();
            case "price" -> order.getPrice();
            case "pendingOrderQty" -> order.getPendingOrderQty();
            case "pendingPrice" -> order.getPendingPrice();
            default -> throw new IllegalArgumentException(field);
        };
    }

    static void appliedOk(CommandDispatch outcome) {
        assertTrue(outcome instanceof CommandDispatch.Applied, outcome.toString());
    }

    static void refusedWith(CommandDispatch outcome, String reasonPart) {
        assertTrue(outcome instanceof CommandDispatch.Refused refused && refused.reason().contains(reasonPart),
                outcome.toString());
    }

    /** The first record on {@code topic} whose value matches (SPEC-0030: the execution topics). */
    @SuppressWarnings("unchecked")
    <T> T awaitRecord(String topic, Class<T> type, Predicate<T> condition) {
        try (Consumer<Object, Object> consumer =
                consumerFactory.createConsumer("it-" + UUID.randomUUID(), null, null, TestCommands.avroValues())) {
            consumer.subscribe(List.of(topic));
            long deadline = System.nanoTime() + TIMEOUT.toNanos();
            while (System.nanoTime() < deadline) {
                for (ConsumerRecord<Object, Object> record : consumer.poll(Duration.ofMillis(200))) {
                    if (type.isInstance(record.value()) && condition.test((T) record.value())) {
                        return (T) record.value();
                    }
                }
            }
        }
        throw new AssertionError("No matching " + type.getSimpleName() + " on " + topic + " within " + TIMEOUT);
    }

    /** Posts a command's JSON to the command API; returns the status and the body. */
    org.springframework.mock.web.MockHttpServletResponse postCommand(String json) throws Exception {
        return mockMvc().perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/api/command/execute")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(json))
                .andReturn().getResponse();
    }

    /** A bust or whack; without a {@code commandId} it gets a fresh one, which the API requires (SPEC-0145). */
    static String bustJson(String type, String orderId, String execId, String commandId) {
        return "{\"type\":\"" + type + "\",\"version\":\"1.0.0\""
                + ",\"commandId\":\"" + (commandId != null ? commandId : UUID.randomUUID().toString()) + "\""
                + (orderId != null ? ",\"orderId\":\"" + orderId + "\"" : "")
                + ",\"executionId\":\"" + execId + "\"}";
    }

    static String correctJson(String orderId, String execRefId, String execId, String lastQty, String lastPx) {
        return "{\"type\":\"ExecutionCorrectCmd\",\"commandId\":\"" + java.util.UUID.randomUUID() + "\",\"version\":\"1.0.0\",\"orderId\":\"" + orderId
                + "\",\"execRefId\":\"" + execRefId + "\",\"execId\":\"" + execId
                + "\",\"lastQty\":" + lastQty + ",\"lastPx\":" + lastPx + "}";
    }

    /** The first OrderMessage for {@code orderId} on the orders topic that matches, with its record. */
    ConsumerRecord<Object, Object> awaitOrderRecord(String orderId, Predicate<OrderMessage> condition) {
        try (Consumer<Object, Object> consumer =
                consumerFactory.createConsumer("it-" + UUID.randomUUID(), null, null, TestCommands.avroValues())) {
            consumer.subscribe(List.of("orders"));
            long deadline = System.nanoTime() + TIMEOUT.toNanos();
            while (System.nanoTime() < deadline) {
                for (ConsumerRecord<Object, Object> record : consumer.poll(Duration.ofMillis(200))) {
                    if (record.value() instanceof OrderMessage message
                            && orderId.equals(message.getOrderId())
                            && condition.test(message)) {
                        return record;
                    }
                }
            }
        }
        throw new AssertionError("No matching OrderMessage for " + orderId + " within " + TIMEOUT);
    }

    /** The {@code stored} values of a taken-off execution's record are those of its row (SPEC-0170). */
    static void assertStoredValues(org.example.common.model.Execution row, org.example.common.model.msg.Execution record) {
        var stored = record.getStored();
        assertNotNull(stored, "the record has no stored values");
        assertEquals(row.getExecType(), stored.getExecType());
        assertEquals(row.getCumQty(), stored.getCumQty());
        assertEquals(row.getLeavesQty(), stored.getLeavesQty());
        assertEquals(row.getAvgPx(), stored.getAvgPx());
        assertNotEquals(record.getExecType() + record.getCumQty(), stored.getExecType() + stored.getCumQty());
    }
}
