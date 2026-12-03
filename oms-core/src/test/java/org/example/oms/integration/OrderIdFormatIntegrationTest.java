package org.example.oms.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.example.common.model.Order;
import org.example.common.model.msg.OrderMessage;
import org.example.common.util.OrderIds;
import org.example.oms.model.OrderEvent;
import org.example.oms.service.command.CommandDispatch;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import com.jayway.jsonpath.JsonPath;

import io.github.jaspeen.ulid.ULID;

/** SPEC-0087: new orders get compact ULID ids; orders that already have an id keep it. */
class OrderIdFormatIntegrationTest extends AbstractOrderTreeIntegrationTest {

    /** AC-1: the response, the order row, its event and its outbox message all carry one ULID. */
    @Test
    void createAssignsUlidOrderId() throws Exception {
        String json = "{\"type\":\"OrderCreateCmd\",\"version\":\"1.0.0\",\"order\":{"
                + "\"clOrdId\":\"CL-" + UUID.randomUUID() + "\",\"sessionId\":\"" + SESSION + "\","
                + "\"account\":\"ACC-TREE\",\"symbol\":\"AAPL\",\"securityId\":\"US0378331005\","
                + "\"side\":\"BUY\",\"ordType\":\"LIMIT\",\"price\":170,\"orderQty\":100,\"timeInForce\":\"DAY\"}}";
        MockHttpServletResponse response = postCommand(json);
        assertTrue(response.getStatus() / 100 == 2, response.getStatus() + " " + response.getContentAsString());
        String orderId = JsonPath.read(response.getContentAsString(), "$.id");

        assertTrue(OrderIds.ULID.matcher(orderId).matches(), orderId);
        assertFalse(orderId.startsWith("ORD-"));
        assertEquals(orderId, order(orderId).getOrderId());
        List<OrderEvent> events = events(orderId);
        assertFalse(events.isEmpty(), "NEW_ORDER recorded");
        assertTrue(events.stream().allMatch(e -> orderId.equals(e.getOrderId())));
        // The relay deletes outbox rows once Kafka acknowledges them, so check what it published.
        ConsumerRecord<Object, Object> published = awaitOrderRecord(orderId, m -> true);
        assertEquals(orderId, ((OrderMessage) published.value()).getOrderId());
        assertEquals(orderId, published.key(), "keyed by the order's (root) id");
    }

    /** AC-2: a market order placed from a client order gets a ULID and names its client order. */
    @Test
    void placedMarketOrderGetsUlidId() {
        String clientId = createClientOrder("1000");
        String marketId = placed(clientId, "300");

        assertTrue(OrderIds.ULID.matcher(marketId).matches(), marketId);
        Order market = order(marketId);
        assertEquals(clientId, market.getParentOrderId());
        assertEquals(clientId, market.getRootOrderId());
    }

    /** AC-3: a later order's id sorts after an earlier one's, and each encodes its creation time. */
    @Test
    void laterOrderSortsAfterEarlier() {
        String first = createDefaultOrder("100");
        String second = createDefaultOrder("100");

        assertTrue(second.compareTo(first) > 0, first + " then " + second);
        for (String orderId : List.of(first, second)) {
            long created = order(orderId).getTransactTime().toEpochMilli();
            long encoded = ULID.fromString(orderId).getTimestamp();
            assertTrue(Math.abs(created - encoded) < 5_000, orderId + ": " + encoded + " vs " + created);
        }
    }

    /** AC-6: an order with a legacy ORD-<uuid> id is accepted, filled, cancel-requested and queried as before. */
    @Test
    void legacyOrderIdKeepsWorking() throws Exception {
        String legacyId = "ORD-" + UUID.randomUUID();
        CommandDispatch created = dispatch(new org.example.common.model.cmd.OrderCreateCmd()
                .type("OrderCreateCmd").order(newOrder("100").orderId(legacyId)));
        appliedOk(created);
        assertEquals(legacyId, ((CommandDispatch.Applied) created).orderId());

        ack(legacyId);
        fillMarket(legacyId + "-F1", legacyId, "40", "170");
        appliedOk(cancelRequest(legacyId));

        String body = mockMvc().perform(MockMvcRequestBuilders.get("/api/query/orders/" + legacyId))
                .andReturn().getResponse().getContentAsString();
        assertEquals(legacyId, JsonPath.read(body, "$.orderId"));
        assertEquals(legacyId, order(legacyId).getOrderId());
        assertEquals(0, new java.math.BigDecimal("40").compareTo(order(legacyId).getCumQty()));
    }

    /** AC-7: a create that carries an orderId keeps it. */
    @Test
    void suppliedOrderIdIsKept() {
        String supplied = OrderIds.next();
        CommandDispatch created = dispatch(new org.example.common.model.cmd.OrderCreateCmd()
                .type("OrderCreateCmd").order(newOrder("100").orderId(supplied)));

        appliedOk(created);
        assertEquals(supplied, ((CommandDispatch.Applied) created).orderId());
        assertEquals(supplied, order(supplied).getOrderId());
    }
}
