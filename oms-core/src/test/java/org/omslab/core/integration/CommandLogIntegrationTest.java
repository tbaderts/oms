package org.omslab.core.integration;

import org.omslab.core.testsupport.WithEveryOmsRole;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;

import org.omslab.common.model.cmd.Command;
import org.omslab.core.model.CommandLogEntry;
import org.omslab.core.model.CommandOutcome;
import org.omslab.core.model.CommandSource;
import org.omslab.core.model.Event;
import org.omslab.core.model.OrderEvent;
import org.omslab.core.security.OmsRole;
import org.omslab.core.testsupport.RestCaller;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import com.jayway.jsonpath.JsonPath;

import io.micrometer.core.instrument.MeterRegistry;
import tools.jackson.databind.ObjectMapper;

/**
 * SPEC-0046: every command received over REST leaves a row in the command log with its outcome. A
 * refused command's row survives the rollback of the command, and losing that row does not change
 * the answer. SPEC-0146: a row of a command that was not applied keeps what was sent, and an
 * operator's redrive call is in the log too.
 */
@WithEveryOmsRole
class CommandLogIntegrationTest extends AbstractKafkaOffIntegrationTest {

    @Autowired private WebApplicationContext webApplicationContext;
    @Autowired private MeterRegistry meterRegistry;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper objectMapper;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext).build();
    }

    /** AC-1 */
    @Test
    void appliedRestCommandIsLogged() throws Exception {
        String orderId = liveOrder();
        String commandId = "C-" + UUID.randomUUID();

        execute(cancelRequest(orderId, commandId)).andExpect(status().isOk());

        CommandLogEntry entry = last(orderId);
        assertEquals(commandId, entry.getCommandId());
        assertEquals("OrderCancelRequestCmd", entry.getType());
        assertEquals(CommandSource.REST, entry.getSource());
        assertNull(entry.getPrincipal(), "REST has no authenticated principal yet");
        assertEquals(CommandOutcome.APPLIED, entry.getOutcome());
        assertNull(entry.getReason());
        OrderEvent event = orderEventRepository.findByOrderIdOrderByVersionAsc(orderId).getLast();
        assertEquals(Event.CXL_REQUEST, event.getEvent());
        assertEquals(event.getVersion(), entry.getOrderVersion());
        assertNotNull(entry.getReceivedAt());
    }

    /** AC-2 */
    @Test
    void refusedRestCommandIsLoggedAndSurvivesRollback() throws Exception {
        String orderId = liveOrder();
        execute(cancelRequest(orderId, "C-" + UUID.randomUUID())).andExpect(status().isOk());
        int eventsBefore = orderEventRepository.findByOrderIdOrderByVersionAsc(orderId).size();
        String commandId = "C-" + UUID.randomUUID();

        execute(cancelRequest(orderId, commandId)).andExpect(status().isBadRequest());

        assertEquals(eventsBefore, orderEventRepository.findByOrderIdOrderByVersionAsc(orderId).size());
        CommandLogEntry entry = last(orderId);
        assertEquals(commandId, entry.getCommandId());
        assertEquals(CommandOutcome.REFUSED, entry.getOutcome());
        assertNull(entry.getOrderVersion());
        assertTrue(entry.getReason() != null && entry.getReason().contains("CANCEL_REQUEST not allowed"), entry.getReason());
    }

    /** AC-11 */
    @Test
    void logWriteFailureLeavesTheResultUnchanged() throws Exception {
        String orderId = liveOrder();
        execute(cancelRequest(orderId, "C-" + UUID.randomUUID())).andExpect(status().isOk());
        String expectedMessage = JsonPath.read(
                execute(cancelRequest(orderId, "C-" + UUID.randomUUID()))
                        .andExpect(status().isBadRequest())
                        .andReturn().getResponse().getContentAsString(),
                "$.message");
        double failuresBefore = meterRegistry.counter("oms.command_log.write_failures").count();
        doThrow(new DataAccessResourceFailureException("command_log unavailable"))
                .when(commandLogRepository)
                .save(argThat((CommandLogEntry entry) -> entry != null && entry.getOutcome() == CommandOutcome.REFUSED));

        execute(cancelRequest(orderId, "C-" + UUID.randomUUID()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(expectedMessage));

        assertEquals(failuresBefore + 1, meterRegistry.counter("oms.command_log.write_failures").count());
    }

    /**
     * Review: a refused create never got an order. Its answer names none, and its row has a null
     * order id rather than the id of an order that was rolled back.
     */
    @Test
    void refusedCreateNamesNoOrder() throws Exception {
        String clOrdId = "CL-" + UUID.randomUUID();
        execute(create(clOrdId)).andExpect(status().isCreated());
        long before = commandLogRepository.count();

        execute(create(clOrdId))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.id").value(""));

        List<CommandLogEntry> added = commandLogRepository.findAll().stream()
                .sorted(java.util.Comparator.comparing(CommandLogEntry::getId))
                .skip(before)
                .toList();
        assertEquals(1, added.size());
        assertEquals("OrderCreateCmd", added.getFirst().getType());
        assertEquals(CommandOutcome.REFUSED, added.getFirst().getOutcome());
        assertNull(added.getFirst().getOrderId(), "no order exists for a refused create");
    }

    /**
     * Review: if the change cannot be completed after it was applied (here, its APPLIED row cannot be
     * written), the command fails as a whole and still leaves a FAILED row.
     */
    @Test
    void failureAfterApplyingIsLoggedFailed() throws Exception {
        String orderId = liveOrder();
        String commandId = "C-" + UUID.randomUUID();
        doThrow(new DataAccessResourceFailureException("command_log unavailable for APPLIED"))
                .when(commandLogRepository)
                .save(argThat((CommandLogEntry entry) -> entry != null && entry.getOutcome() == CommandOutcome.APPLIED));
        int eventsBefore = orderEventRepository.findByOrderIdOrderByVersionAsc(orderId).size();

        execute(cancelRequest(orderId, commandId)).andExpect(status().isInternalServerError());

        assertEquals(eventsBefore, orderEventRepository.findByOrderIdOrderByVersionAsc(orderId).size(), "rolled back");
        CommandLogEntry entry = last(orderId);
        assertEquals(commandId, entry.getCommandId());
        assertEquals(CommandOutcome.FAILED, entry.getOutcome());
        assertTrue(entry.getReason().contains("command_log unavailable"), entry.getReason());
    }

    /** SPEC-0146 AC-1 */
    @Test
    void aRefusedRestCommandKeepsItsPayload() throws Exception {
        String orderId = liveOrder();
        String sent = "{\"type\":\"OrderReplaceRequestCmd\",\"apiVersion\":\"1.0.0\",\"commandId\":\"R-" + UUID.randomUUID()
                + "\",\"orderId\":\"" + orderId + "\",\"orderQty\":120.12345678,\"price\":170.5}";
        execute(cancelRequest(orderId, "C-" + UUID.randomUUID())).andExpect(status().isOk());

        execute(sent).andExpect(status().isBadRequest());

        CommandLogEntry entry = last(orderId);
        assertEquals(CommandOutcome.REFUSED, entry.getOutcome());
        assertSent(sent, entry);
    }

    /** SPEC-0146 AC-3: the same for a command that fails and rolls back. */
    @Test
    void aFailedCommandKeepsItsPayload() throws Exception {
        String orderId = liveOrder();
        String sent = cancelRequest(orderId, "C-" + UUID.randomUUID());
        int eventsBefore = orderEventRepository.findByOrderIdOrderByVersionAsc(orderId).size();
        doThrow(new IllegalStateException("a bug")).when(orderEventRepository)
                .saveAndFlush(argThat((OrderEvent event) -> event != null && orderId.equals(event.getOrderId())));

        execute(sent).andExpect(status().isInternalServerError());

        assertEquals(eventsBefore, orderEventRepository.findByOrderIdOrderByVersionAsc(orderId).size(), "rolled back");
        CommandLogEntry entry = last(orderId);
        assertEquals(CommandOutcome.FAILED, entry.getOutcome());
        assertSent(sent, entry);
    }

    /** SPEC-0146 AC-4 */
    @Test
    void anAppliedCommandHasNoPayload() throws Exception {
        String orderId = liveOrder();

        List<CommandLogEntry> entries = commandLogRepository.findByOrderIdOrderByReceivedAtAscIdAsc(orderId);

        assertEquals(2, entries.size());
        for (CommandLogEntry entry : entries) {
            assertEquals(CommandOutcome.APPLIED, entry.getOutcome());
            assertNull(entry.getPayload(), "the command is in the event");
        }
    }

    /**
     * SPEC-0146: a text PostgreSQL's jsonb cannot hold must not cost the whole row, which was written
     * before the payload existed.
     */
    @Test
    void aPayloadTheDatabaseCannotHoldIsLeftOutOfTheRow() throws Exception {
        String orderId = liveOrder();
        execute(cancelRequest(orderId, "C-" + UUID.randomUUID())).andExpect(status().isOk());

        execute("{\"type\":\"OrderCancelRequestCmd\",\"commandId\":\"C-NUL\",\"apiVersion\":\"a\\u0000b\",\"orderId\":\"" + orderId + "\"}")
                .andExpect(status().isBadRequest());

        CommandLogEntry entry = last(orderId);
        assertEquals("C-NUL", entry.getCommandId());
        assertNull(entry.getPayload());
        assertTrue(entry.getReason().endsWith(" (payload with a NUL character not stored)"), entry.getReason());
    }

    /** SPEC-0146 AC-8 */
    @Test
    void anOutboxRedriveIsInTheCommandLog() throws Exception {
        String orderId = "O-RED-" + UUID.randomUUID();
        Long id = jdbc.queryForObject("insert into outbox (id, aggregate_type, message_key, order_id, topic, event_id, order_version, "
                + "created_at, attempts, parked_at, dead_letter_topic) values (nextval('outbox_seq'), 'ORDER', ?, ?, 'orders', 902, 2, "
                + "now(), 1, now(), 'orders.oms-core.DLT') returning id", Long.class, orderId, orderId);
        try {
            RestCaller.as("ops-1", OmsRole.OPS, () -> mockMvc.perform(post("/api/command/admin/outbox/messages/{id}/redrive", id)))
                    .andExpect(status().isAccepted());
        } finally {
            jdbc.update("delete from outbox where id = ?", id);
        }

        List<CommandLogEntry> entries = commandLogRepository.findByOrderIdOrderByReceivedAtAscIdAsc(orderId);
        assertEquals(1, entries.size());
        CommandLogEntry entry = entries.getFirst();
        assertEquals(CommandSource.REDRIVE, entry.getSource());
        assertEquals("OutboxRedrive", entry.getType());
        assertEquals(CommandOutcome.APPLIED, entry.getOutcome());
        assertEquals("ops-1", entry.getPrincipal(), "the operator");
        assertTrue(entry.getReason().startsWith("REDRIVEN outbox/" + id), entry.getReason());
        assertEquals("outbox/" + id, JsonPath.read(entry.getPayload(), "$.target"));
        assertEquals("REDRIVEN", JsonPath.read(entry.getPayload(), "$.result"));
        assertNull(entry.getCommandId());
        assertNull(entry.getOrderVersion());
    }

    /** SPEC-0146 AC-7: a redrive that was refused is recorded as well. */
    @Test
    void aRedriveOfNothingIsInTheCommandLog() throws Exception {
        mockMvc.perform(post("/api/command/admin/outbox/messages/{id}/redrive", 987654321987L)).andExpect(status().isNotFound());

        List<CommandLogEntry> entries = commandLogRepository.findAll().stream()
                .filter(e -> e.getReason() != null && e.getReason().startsWith("NOT_FOUND outbox/987654321987")).toList();
        assertEquals(1, entries.size());
        assertEquals(CommandSource.REDRIVE, entries.getFirst().getSource());
        assertEquals(CommandOutcome.REFUSED, entries.getFirst().getOutcome());
        assertNull(entries.getFirst().getOrderId());
    }

    /** SPEC-0146 AC-9: losing the row changes neither a refusal nor a forbidden command's answer. */
    @Test
    void aFailingLogWriteDoesNotChangeARefusal() throws Exception {
        String orderId = liveOrder();
        String refused = cancelRequest(orderId, "C-" + UUID.randomUUID());
        execute(cancelRequest(orderId, "C-" + UUID.randomUUID())).andExpect(status().isOk());
        String forbidden = "{\"type\":\"OrderAcceptCmd\",\"commandId\":\"A-1\",\"orderId\":\"" + orderId + "\"}";
        String refusal = execute(refused).andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();
        String denial = withoutTime(RestCaller.as("client-1", OmsRole.CLIENT, () -> execute(forbidden))
                .andExpect(status().isForbidden()).andReturn().getResponse().getContentAsString());
        int rows = commandLogRepository.findByOrderIdOrderByReceivedAtAscIdAsc(orderId).size();
        double failures = meterRegistry.counter("oms.command_log.write_failures").count();
        doThrow(new DataAccessResourceFailureException("command_log unavailable")).when(commandLogRepository)
                .save(argThat((CommandLogEntry entry) -> entry != null && orderId.equals(entry.getOrderId())));

        execute(refused).andExpect(status().isBadRequest()).andExpect(content().string(refusal));
        assertEquals(failures + 1, meterRegistry.counter("oms.command_log.write_failures").count());

        String answer = RestCaller.as("client-1", OmsRole.CLIENT, () -> execute(forbidden))
                .andExpect(status().isForbidden()).andReturn().getResponse().getContentAsString();
        assertEquals(denial, withoutTime(answer));
        assertEquals(failures + 2, meterRegistry.counter("oms.command_log.write_failures").count());
        assertEquals(rows, commandLogRepository.findByOrderIdOrderByReceivedAtAscIdAsc(orderId).size());
    }

    // --- helpers -------------------------------------------------------------------------------

    /** The payload holds every field that was sent, with its value, and is the same command to the API. */
    private void assertSent(String sent, CommandLogEntry entry) {
        assertNotNull(entry.getPayload(), "the command is kept");
        assertEquals(objectMapper.readValue(sent, Command.class), objectMapper.readValue(entry.getPayload(), Command.class));
        var stored = objectMapper.readTree(entry.getPayload());
        objectMapper.readTree(sent).properties().forEach(field -> {
            var value = stored.path(field.getKey());
            if (field.getValue().isNumber()) {
                assertEquals(0, field.getValue().decimalValue().compareTo(value.decimalValue()), field.getKey());
            } else {
                assertEquals(field.getValue(), value, field.getKey());
            }
        });
    }

    /** A problem detail without the one field that differs between two equal answers. */
    private static String withoutTime(String problem) {
        return problem.replaceAll("\"timestamp\":\"[^\"]*\"", "");
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder commandRequest(String body) {
        return post("/api/command/execute").contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static String create(String clOrdId) {
        return "{\"type\":\"OrderCreateCmd\",\"apiVersion\":\"1.0.0\",\"order\":{"
                + "\"sessionId\":\"SES-CL\",\"clOrdId\":\"" + clOrdId + "\",\"account\":\"ACC-CL\","
                + "\"symbol\":\"AAPL\",\"side\":\"BUY\",\"ordType\":\"LIMIT\",\"orderQty\":100,\"price\":170,"
                + "\"timeInForce\":\"DAY\"}}";
    }

    private String liveOrder() throws Exception {
        String body = execute("{\"type\":\"OrderCreateCmd\",\"apiVersion\":\"1.0.0\",\"order\":{"
                        + "\"sessionId\":\"SES-CL\",\"clOrdId\":\"CL-" + UUID.randomUUID() + "\",\"account\":\"ACC-CL\","
                        + "\"symbol\":\"AAPL\",\"side\":\"BUY\",\"ordType\":\"LIMIT\",\"orderQty\":100,\"price\":170,"
                        + "\"timeInForce\":\"DAY\"}}")
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String orderId = JsonPath.read(body, "$.id");
        execute("{\"type\":\"OrderAcceptCmd\",\"commandId\":\"" + java.util.UUID.randomUUID() + "\",\"apiVersion\":\"1.0.0\",\"orderId\":\"" + orderId + "\"}")
                .andExpect(status().isOk());
        return orderId;
    }

    private static String cancelRequest(String orderId, String commandId) {
        return "{\"type\":\"OrderCancelRequestCmd\",\"apiVersion\":\"1.0.0\",\"orderId\":\"" + orderId
                + "\",\"commandId\":\"" + commandId + "\"}";
    }

    private ResultActions execute(String body) throws Exception {
        return mockMvc.perform(commandRequest(body));
    }

    private CommandLogEntry last(String orderId) {
        List<CommandLogEntry> entries = commandLogRepository.findByOrderIdOrderByReceivedAtAscIdAsc(orderId);
        assertTrue(!entries.isEmpty(), "the order has a command log");
        return entries.getLast();
    }
}
