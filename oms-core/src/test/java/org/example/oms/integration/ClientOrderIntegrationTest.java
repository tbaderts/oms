package org.example.oms.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.List;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.example.common.model.Leg;
import org.example.common.model.Order;
import org.example.common.model.State;
import org.example.common.model.msg.OrderMessage;
import org.example.oms.model.Event;
import org.example.oms.model.OrderEvent;
import org.example.oms.service.command.CommandDispatch;
import org.junit.jupiter.api.Test;

/** SPEC-0022: client orders (leg CLI) and what they accept; orders created without a leg. */
class ClientOrderIntegrationTest extends AbstractOrderTreeIntegrationTest {

    /** AC-1. */
    @Test
    void createsLiveClientOrderThatStaysInTheOms() {
        String clientId = createClientOrder("1000");

        Order client = order(clientId);
        assertEquals(Leg.CLI, client.getLeg());
        assertEquals(State.LIVE, client.getState(), "accepted by the OMS, never sent to a venue");
        assertEquals(clientId, client.getRootOrderId(), "a root is its own root");
        assertEquals(0, BigDecimal.ZERO.compareTo(client.getPlaceQty()));
        assertEquals(0, new BigDecimal("1000").compareTo(client.getLeavesQty()));
        assertEquals(null, client.getMarketSendTime(), "never released downstream");

        List<OrderEvent> events = events(clientId);
        assertEquals(1, events.size());
        assertEquals(Event.NEW_ORDER, events.get(0).getEvent());
        assertEquals(State.LIVE, events.get(0).getResultingState());
        assertEquals(clientId, events.get(0).getRootOrderId());

        ConsumerRecord<Object, Object> record = awaitOrderRecord(clientId, m -> true);
        OrderMessage message = (OrderMessage) record.value();
        assertEquals("CLI", message.getLeg());
        assertEquals(clientId, record.key(), "keyed by the root, as every order message");
        assertEquals(0, BigDecimal.ZERO.compareTo(message.getPlaceQty()));
    }

    /** AC-2: an order created without a leg is a standalone market order, sent to the venue as before. */
    @Test
    void defaultCreateIsStandaloneMarketOrder() {
        String orderId = createDefaultOrder("100");

        Order order = order(orderId);
        assertEquals(Leg.MKT, order.getLeg());
        assertEquals(State.UNACK, order.getState(), "sent to the venue");
        assertEquals(orderId, order.getRootOrderId());
        assertEquals(null, order.getPlaceQty(), "placeQty belongs to client orders");

        OrderMessage message = (OrderMessage) awaitOrderRecord(orderId, m -> true).value();
        assertEquals("MKT", message.getLeg());
    }

    /** Design D11: every filled order carries its fill-weighted avgPx, on the order and in its message. */
    @Test
    void marketOrderCarriesItsAvgPx() throws Exception {
        String orderId = createLiveOrder();
        assertEquals(201, postFill(orderId + "-F1", orderId, "40", null, "170"));
        assertEquals(201, postFill(orderId + "-F2", orderId, "60", null, "171"));

        BigDecimal expected = new BigDecimal("170.6"); // (40 x 170 + 60 x 171) / 100
        assertEquals(0, expected.compareTo(order(orderId).getAvgPx()));
        String dto = mockMvc().perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/api/query/orders/" + orderId))
                .andReturn().getResponse().getContentAsString();
        assertEquals(0, expected.compareTo(new BigDecimal(com.jayway.jsonpath.JsonPath.read(dto, "$.avgPx").toString())));
        awaitOrderRecord(orderId, m -> m.getAvgPx() != null && m.getAvgPx().compareTo(expected) == 0);
    }

    /** AC-9: venue-side commands address a market order, never a client order. */
    @Test
    void refusesVenueCommandsOnClientOrder() throws Exception {
        String clientId = createClientOrder("1000");
        long version = order(clientId).getTxNr();

        for (org.example.common.model.cmd.Command command : List.of(
                new org.example.common.model.cmd.OrderAcceptCmd().orderId(clientId).type("OrderAcceptCmd"),
                new org.example.common.model.cmd.OrderRejectCmd().orderId(clientId).type("OrderRejectCmd"),
                new org.example.common.model.cmd.OrderCancelCmd().orderId(clientId).type("OrderCancelCmd"),
                new org.example.common.model.cmd.OrderCancelRejectCmd().orderId(clientId).type("OrderCancelRejectCmd"))) {
            CommandDispatch outcome = dispatch(command);
            assertTrue(outcome instanceof CommandDispatch.Refused, command.getType() + ": " + outcome);
        }
        assertEquals(400, postFill(clientId + "-F1", clientId, "10", null), "fills apply to market orders");

        Order unchanged = order(clientId);
        assertEquals(version, unchanged.getTxNr());
        assertEquals(State.LIVE, unchanged.getState());
        assertEquals(null, unchanged.getCancelState());
    }

    /** AC-9: with no market order open, a client order cancels at once: nothing to ask a venue. */
    @Test
    void cancelRequestCancelsClientWithoutOpenChildren() {
        String clientId = createClientOrder("1000");
        String rejected = placed(clientId, "300");
        assertTrue(dispatch(new org.example.common.model.cmd.OrderRejectCmd().orderId(rejected).type("OrderRejectCmd"))
                instanceof CommandDispatch.Applied);

        CommandDispatch outcome = dispatch(
                new org.example.common.model.cmd.OrderCancelRequestCmd().orderId(clientId).type("OrderCancelRequestCmd"));

        assertTrue(outcome instanceof CommandDispatch.Applied, outcome.toString());
        Order cancelled = order(clientId);
        assertEquals(State.CXL, cancelled.getState());
        assertEquals(org.example.common.model.CancelState.CXL, cancelled.getCancelState(), "never left pending");
        assertEquals(0, BigDecimal.ZERO.compareTo(cancelled.getLeavesQty()));
        List<OrderEvent> events = events(clientId);
        assertEquals(Event.CXL, events.get(events.size() - 1).getEvent());
    }

    /** SPEC-0022 AC-9, superseded by SPEC-0023 AC-1: a cancel with an open market order fans out to it. */
    @Test
    void cancelRequestWithOpenChildFansOut() {
        String clientId = createClientOrder("1000");
        String open = placed(clientId, "300");

        CommandDispatch outcome = dispatch(
                new org.example.common.model.cmd.OrderCancelRequestCmd().orderId(clientId).type("OrderCancelRequestCmd"));

        assertTrue(outcome instanceof CommandDispatch.Applied, outcome.toString());
        assertEquals(State.LIVE, order(clientId).getState());
        assertEquals(org.example.common.model.CancelState.PCXL, order(clientId).getCancelState());
        assertEquals(State.UNACK, order(open).getState());
        assertEquals(org.example.common.model.CancelState.PCXL, order(open).getCancelState(), "the market order is asked");
    }

    /** A market order is placed from a client order with OrderPlaceCmd, never created under it. */
    @Test
    void createUnderClientOrderIsRefused() {
        String clientId = createClientOrder("1000");

        CommandDispatch outcome = dispatch(new org.example.common.model.cmd.OrderCreateCmd()
                .type("OrderCreateCmd")
                .order(newOrder("100").parentOrderId(clientId).rootOrderId(clientId)));

        assertTrue(outcome instanceof CommandDispatch.Refused refused && refused.reason().contains("OrderPlaceCmd"),
                "refused: " + outcome);
        assertEquals(0, BigDecimal.ZERO.compareTo(order(clientId).getPlaceQty()));
    }
}
