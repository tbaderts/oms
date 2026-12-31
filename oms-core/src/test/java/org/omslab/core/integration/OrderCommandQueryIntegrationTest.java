package org.omslab.core.integration;

import org.omslab.core.security.OmsRole;
import org.omslab.core.testsupport.RestCaller;
import org.omslab.core.testsupport.WithEveryOmsRole;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import com.jayway.jsonpath.JsonPath;

/**
 * SPEC-0046 AC-10: an order's command log is read through the contracted query operation
 * {@code GET /api/query/orders/{orderId}/commands}, oldest first, in the contracted shape.
 */
@WithEveryOmsRole
class OrderCommandQueryIntegrationTest extends AbstractKafkaOffIntegrationTest {

    private static final Set<String> CONTRACTED_PROPERTIES = Set.of(
            "commandId", "type", "orderId", "receivedAt", "source", "principal", "outcome", "reason", "orderVersion", "payload");

    @Autowired private WebApplicationContext webApplicationContext;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext).build();
    }

    @Test
    void unknownOrderReturnsEmptyArray() throws Exception {
        mockMvc.perform(get("/api/query/orders/{orderId}/commands", "NO-SUCH-ORDER"))
                .andExpect(status().isOk())
                .andExpect(content().json("[]"));
    }

    @Test
    void entriesHaveOnlyContractedPropertiesInReceivedOrder() throws Exception {
        String orderId = createdOrder();
        execute("{\"type\":\"OrderAcceptCmd\",\"apiVersion\":\"1.0.0\",\"orderId\":\"" + orderId + "\",\"commandId\":\"A-1\"}", 200);
        execute(cancelRequest(orderId, "C-1"), 200);
        execute(cancelRequest(orderId, "C-2"), 400);

        List<Map<String, Object>> entries = JsonPath.read(
                mockMvc.perform(get("/api/query/orders/{orderId}/commands", orderId))
                        .andExpect(status().isOk())
                        .andReturn().getResponse().getContentAsString(),
                "$");

        assertEquals(List.of("OrderCreateCmd", "OrderAcceptCmd", "OrderCancelRequestCmd", "OrderCancelRequestCmd"),
                entries.stream().map(e -> e.get("type")).toList());
        assertEquals(List.of("APPLIED", "APPLIED", "APPLIED", "REFUSED"),
                entries.stream().map(e -> e.get("outcome")).toList());
        assertEquals(List.of(1, 2, 3), entries.subList(0, 3).stream().map(e -> ((Number) e.get("orderVersion")).intValue()).toList());
        Instant previous = Instant.MIN;
        for (Map<String, Object> entry : entries) {
            assertTrue(CONTRACTED_PROPERTIES.containsAll(entry.keySet()), "uncontracted properties in " + entry.keySet());
            assertEquals("REST", entry.get("source"));
            assertEquals(orderId, entry.get("orderId"));
            Instant receivedAt = Instant.parse((String) entry.get("receivedAt"));
            assertTrue(!receivedAt.isBefore(previous), "oldest first");
            previous = receivedAt;
        }
        assertEquals("C-2", entries.getLast().get("commandId"));
        assertTrue(((String) entries.getLast().get("reason")).contains("not allowed"));
    }

    /** SPEC-0146 AC-10 */
    @Test
    void refusedAndForbiddenCommandsAreReturnedWithTheirPayload() throws Exception {
        String orderId = createdOrder();
        execute("{\"type\":\"OrderAcceptCmd\",\"orderId\":\"" + orderId + "\",\"commandId\":\"A-2\"}", 200);
        execute(cancelRequest(orderId, "C-3"), 200);
        execute(cancelRequest(orderId, "C-4"), 400);
        RestCaller.as("client-1", OmsRole.CLIENT, () -> execute("{\"type\":\"OrderRejectCmd\",\"commandId\":\"F-1\",\"orderId\":\"" + orderId + "\",\"text\":\"forged\"}", 403));

        String body = mockMvc.perform(get("/api/query/orders/{orderId}/commands", orderId))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        List<Map<String, Object>> entries = JsonPath.read(body, "$");

        assertEquals(List.of("APPLIED", "APPLIED", "APPLIED", "REFUSED", "FORBIDDEN"),
                entries.stream().map(e -> e.get("outcome")).toList());
        for (Map<String, Object> applied : entries.subList(0, 3)) {
            assertNull(applied.get("payload"), "an applied command is in its event");
        }
        assertEquals("OrderCancelRequestCmd", JsonPath.read(body, "$[3].payload.type"));
        assertEquals("C-4", JsonPath.read(body, "$[3].payload.commandId"));
        assertEquals("OrderRejectCmd", JsonPath.read(body, "$[4].payload.type"));
        assertEquals("forged", JsonPath.read(body, "$[4].payload.text"));
        assertEquals(orderId, JsonPath.read(body, "$[4].payload.orderId"));
        assertEquals("client-1", JsonPath.read(body, "$[4].principal"));
    }

    @Test
    void apiDocsDeclareTheOperation() throws Exception {
        String docs = mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertEquals("getOrderCommands",
                JsonPath.read(docs, "$.paths['/api/query/orders/{orderId}/commands'].get.operationId"));
    }

    // --- helpers -------------------------------------------------------------------------------

    private String createdOrder() throws Exception {
        String body = execute("{\"type\":\"OrderCreateCmd\",\"apiVersion\":\"1.0.0\",\"order\":{"
                + "\"sessionId\":\"SES-CQ\",\"clOrdId\":\"CL-" + UUID.randomUUID() + "\",\"account\":\"ACC-CQ\","
                + "\"symbol\":\"AAPL\",\"side\":\"BUY\",\"ordType\":\"LIMIT\",\"orderQty\":100,\"price\":170,"
                + "\"timeInForce\":\"DAY\"}}", 201);
        return JsonPath.read(body, "$.id");
    }

    private static String cancelRequest(String orderId, String commandId) {
        return "{\"type\":\"OrderCancelRequestCmd\",\"apiVersion\":\"1.0.0\",\"orderId\":\"" + orderId
                + "\",\"commandId\":\"" + commandId + "\"}";
    }

    private String execute(String body, int expectedStatus) throws Exception {
        return mockMvc.perform(post("/api/command/execute").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().is(expectedStatus))
                .andReturn().getResponse().getContentAsString();
    }
}
