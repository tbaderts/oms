package org.omslab.core.integration;

import org.omslab.core.testsupport.WithEveryOmsRole;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;

import org.omslab.common.model.Order;
import org.omslab.common.model.State;
import org.omslab.core.model.CommandLogEntry;
import org.omslab.core.model.CommandOutcome;
import org.omslab.core.model.Event;
import org.omslab.core.model.OrderEvent;
import org.omslab.core.repository.ExecutionRepository;
import org.omslab.core.repository.OrderRepository;
import org.omslab.core.repository.OutboxRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import com.jayway.jsonpath.JsonPath;

/**
 * SPEC-0046: a command whose commandId the order already applied gets one answer on every path, a
 * typed 409, and writes nothing; and the acknowledgement is a lifecycle action like any other.
 */
@WithEveryOmsRole
class DuplicateCommandIntegrationTest extends AbstractKafkaOffIntegrationTest {

    @Autowired private WebApplicationContext webApplicationContext;
    @Autowired private OrderRepository orderRepository;
    @Autowired private ExecutionRepository executionRepository;
    @Autowired private OutboxRepository outboxRepository;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext).build();
    }

    /**
     * SPEC-0205 AC-7, AC-8: an id of the order on a command with other content is not "already applied". The
     * 409 has a type of its own and names the repeated id.
     */
    @Test
    void conflictsOverRestAre409ConflictingRepeat() throws Exception {
        String orderId = accept(createOrder(), "A-" + UUID.randomUUID()).orderId();
        String commandId = "F-" + UUID.randomUUID();
        String newId = "F-" + UUID.randomUUID();
        String execId = orderId + "-E1";
        execute(fill(orderId, commandId, execId, 50, 170)).andExpect(status().isCreated());
        String replaceId = "R-" + UUID.randomUUID();
        execute(replaceRequest(orderId, replaceId, 165)).andExpect(status().isOk());

        // A used execId with another quantity or price.
        assertConflict(orderId, newId, fill(orderId, newId, execId, 40, 170), "execId", execId, "lastQty 50 -> 40");
        assertConflict(orderId, newId, fill(orderId, newId, execId, 50, 171), "execId", execId, "lastPx 170 -> 171");
        // A used commandId with another fill, another type or another value.
        assertConflict(orderId, commandId, fill(orderId, commandId, orderId + "-E2", 50, 170), "commandId", commandId, "execId " + execId);
        assertConflict(orderId, commandId, acceptCmd(orderId, commandId), "commandId", commandId,
                "type ExecutionCreateCmd -> OrderAcceptCmd");
        assertConflict(orderId, replaceId, replaceRequest(orderId, replaceId, 166), "commandId", replaceId, "price 165 -> 166");

        // The true repeats still say that they were applied.
        for (String repeat : List.of(fill(orderId, commandId, execId, 50, 170), fill(orderId, newId, execId, 50, 170),
                replaceRequest(orderId, replaceId, 165))) {
            execute(repeat).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.type").value("urn:oms:error:duplicate-command"));
        }
    }

    private void assertConflict(
            String orderId, String commandId, String body, String idName, String id, String difference) throws Exception {
        Order before = orderRepository.findByOrderId(orderId).orElseThrow();
        long executions = executionRepository.count();
        int events = events(orderId).size();
        long outbox = outboxRepository.count();

        String detail = JsonPath.read(execute(body)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value("urn:oms:error:conflicting-repeat"))
                .andExpect(jsonPath("$.orderId").value(orderId))
                .andExpect(jsonPath("$." + idName).value(id))
                .andReturn().getResponse().getContentAsString(), "$.detail");

        assertTrue(detail.startsWith(idName + " " + id) && detail.contains(difference), detail);
        assertEquals(before.getVersion(), orderRepository.findByOrderId(orderId).orElseThrow().getVersion());
        assertEquals(executions, executionRepository.count(), "no second execution");
        assertEquals(events, events(orderId).size(), "no event");
        assertEquals(outbox, outboxRepository.count(), "nothing staged");
        CommandLogEntry last = commandLogRepository.findByOrderIdOrderByReceivedAtAscIdAsc(orderId).getLast();
        assertEquals(commandId, last.getCommandId());
        assertEquals(CommandOutcome.REFUSED, last.getOutcome());
        assertEquals(detail, last.getReason());
    }

    /** AC-7: a repeated lifecycle command is the same typed 409 (it was a 400 before SPEC-0046). */
    @Test
    void repeatedLifecycleCommandIs409() throws Exception {
        String orderId = accept(createOrder(), "A-" + UUID.randomUUID()).orderId();
        String commandId = "C-" + UUID.randomUUID();
        String cancelRequest = "{\"type\":\"OrderCancelRequestCmd\",\"apiVersion\":\"1.0.0\",\"orderId\":\"" + orderId
                + "\",\"commandId\":\"" + commandId + "\"}";
        execute(cancelRequest).andExpect(status().isOk());
        Order before = orderRepository.findByOrderId(orderId).orElseThrow();

        execute(cancelRequest)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value("urn:oms:error:duplicate-command"));

        Order after = orderRepository.findByOrderId(orderId).orElseThrow();
        assertEquals(before.getVersion(), after.getVersion(), "the order is unchanged");
        assertEquals(before.getCancelState(), after.getCancelState());
        assertRefusedAsDuplicate(orderId, commandId);
    }

    /**
     * AC-6/AC-7, the race: two deliveries that both pass the dedup lookup meet the unique
     * {@code (order_id, command_id)} in Postgres, and the loser gets the same typed 409. The lookup is
     * made to miss for this commandId to stage the race deterministically.
     */
    @Test
    void commandIdConstraintRaceIsTheSame409() throws Exception {
        String orderId = accept(createOrder(), "A-" + UUID.randomUUID()).orderId();
        String commandId = "C-RACE-" + UUID.randomUUID();
        String cancelRequest = "{\"type\":\"OrderCancelRequestCmd\",\"apiVersion\":\"1.0.0\",\"orderId\":\"" + orderId
                + "\",\"commandId\":\"" + commandId + "\"}";
        execute(cancelRequest).andExpect(status().isOk());
        // LIVE/REJ again, so the state allows another cancel request; only the commandId gives it away.
        execute("{\"type\":\"OrderCancelRejectCmd\",\"commandId\":\"" + java.util.UUID.randomUUID() + "\",\"apiVersion\":\"1.0.0\",\"orderId\":\"" + orderId + "\"}")
                .andExpect(status().isOk());
        org.mockito.Mockito.doReturn(java.util.Optional.empty())
                .when(orderEventRepository).findCommandJson(orderId, commandId);
        int events = events(orderId).size();

        execute(cancelRequest)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value("urn:oms:error:duplicate-command"))
                .andExpect(jsonPath("$.commandId").value(commandId));

        assertEquals(events, events(orderId).size(), "the raced event was rolled back");
        assertRefusedAsDuplicate(orderId, commandId);
    }

    /** AC-8: accept once; a repeat is a duplicate; any accept of a non-UNACK order is refused. */
    @Test
    void acceptAppliesOnceAndRefusesRepeatAndNonUnack() throws Exception {
        String orderId = createOrder();
        String commandId = "A-" + UUID.randomUUID();

        Accepted accepted = accept(orderId, commandId);
        assertEquals("Order accepted successfully: " + orderId, accepted.message());
        Order live = orderRepository.findByOrderId(orderId).orElseThrow();
        assertEquals(State.LIVE, live.getState());
        assertNotNull(live.getMarketAckTime(), "the market ack is stamped");
        assertEquals(1, events(orderId).stream().filter(e -> e.getEvent() == Event.ACK).count());

        execute(acceptCmd(orderId, commandId))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value("urn:oms:error:duplicate-command"));
        execute(acceptCmd(orderId, "A-" + UUID.randomUUID())).andExpect(status().isBadRequest());
        assertEquals(1, events(orderId).stream().filter(e -> e.getEvent() == Event.ACK).count(), "still one ACK");

        execute(fill(orderId, "F-" + UUID.randomUUID(), orderId + "-ALL")).andExpect(status().isCreated());
        assertEquals(State.FILLED, orderRepository.findByOrderId(orderId).orElseThrow().getState());
        execute(acceptCmd(orderId, "A-" + UUID.randomUUID())).andExpect(status().isBadRequest());
        assertEquals(State.FILLED, orderRepository.findByOrderId(orderId).orElseThrow().getState(),
                "an ACK never reopens a filled order");
    }

    // --- helpers -------------------------------------------------------------------------------

    record Accepted(String orderId, String message) {}

    private String createOrder() throws Exception {
        String body = execute("{\"type\":\"OrderCreateCmd\",\"apiVersion\":\"1.0.0\",\"order\":{"
                        + "\"sessionId\":\"SES-DUP\",\"clOrdId\":\"CL-" + UUID.randomUUID() + "\",\"account\":\"ACC-DUP\","
                        + "\"symbol\":\"AAPL\",\"side\":\"BUY\",\"ordType\":\"LIMIT\",\"orderQty\":100,\"price\":170,"
                        + "\"timeInForce\":\"DAY\"}}")
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.id");
    }

    private Accepted accept(String orderId, String commandId) throws Exception {
        String body = execute(acceptCmd(orderId, commandId))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return new Accepted(orderId, JsonPath.read(body, "$.message"));
    }

    private static String acceptCmd(String orderId, String commandId) {
        return "{\"type\":\"OrderAcceptCmd\",\"apiVersion\":\"1.0.0\",\"orderId\":\"" + orderId
                + "\",\"commandId\":\"" + commandId + "\"}";
    }

    private static String replaceRequest(String orderId, String commandId, int price) {
        return "{\"type\":\"OrderReplaceRequestCmd\",\"apiVersion\":\"1.0.0\",\"orderId\":\"" + orderId
                + "\",\"commandId\":\"" + commandId + "\",\"price\":" + price + "}";
    }

    private static String fill(String orderId, String commandId, String execId) {
        return fill(orderId, commandId, execId, 100, 170);
    }

    private static String fill(String orderId, String commandId, String execId, int lastQty, int lastPx) {
        return "{\"type\":\"ExecutionCreateCmd\",\"apiVersion\":\"1.0.0\",\"commandId\":\"" + commandId + "\","
                + "\"execution\":{\"symbol\":\"AAPL\",\"execId\":\"" + execId + "\",\"orderId\":\"" + orderId + "\","
                + "\"lastQty\":" + lastQty + ",\"lastPx\":" + lastPx + ",\"execType\":\"F\"}}";
    }

    private ResultActions execute(String body) throws Exception {
        return mockMvc.perform(post("/api/command/execute").contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private List<OrderEvent> events(String orderId) {
        return orderEventRepository.findByOrderIdOrderByVersionAsc(orderId);
    }

    private void assertRefusedAsDuplicate(String orderId, String commandId) {
        CommandLogEntry last = commandLogRepository.findByOrderIdOrderByReceivedAtAscIdAsc(orderId).getLast();
        assertEquals(commandId, last.getCommandId());
        assertEquals(CommandOutcome.REFUSED, last.getOutcome());
        assertTrue(last.getReason() != null && last.getReason().contains("Duplicate"), last.getReason());
    }
}
