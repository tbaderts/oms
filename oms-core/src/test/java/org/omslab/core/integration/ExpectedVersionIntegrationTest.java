package org.omslab.core.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.omslab.common.model.msg.CommandHeader;
import org.omslab.core.model.CommandLogEntry;
import org.omslab.core.model.CommandOutcome;
import org.omslab.core.repository.CommandLogRepository;
import org.omslab.core.repository.OrderEventRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;

import io.micrometer.core.instrument.MeterRegistry;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * SPEC-0050: a command may say which order version it acted on; a command whose expected version
 * is not the order's current version is refused (not a conflict), and an applied command's answer
 * says which version it produced.
 *
 * <p>Runs in the default world (SPEC-0113): its dead-letter and command-log reads are keyed by order
 * id, and the dead-letter topic is the one the error policy really writes, {@code <topic>.oms-core.DLT} (D14).
 */
class ExpectedVersionIntegrationTest extends AbstractFillFlowIntegrationTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();


    @Autowired org.omslab.core.service.command.HeldKeys heldKeys;
    @Autowired CommandLogRepository commandLog;
    @Autowired OrderEventRepository orderEventRepository;
    @Autowired MeterRegistry meterRegistry;
    @Autowired org.omslab.kafka.errors.DeadLetters deadLetterTopics;
    @org.springframework.beans.factory.annotation.Value("${kafka.command-topic}") String commandTopic;
    @Autowired JdbcTemplate jdbc;

    /** AC-1: a fill and a cancel request that name the current version apply and report the next. */
    @Test
    void matchingVersionApplies() throws Exception {
        String orderId = createLiveOrder();
        long n = version(orderId);

        MockHttpServletResponse fill = execute(fillJson(orderId, orderId + "-E1", "10", n));
        assertEquals(201, fill.getStatus(), fill.getContentAsString());
        assertEquals(n + 1, body(fill).get("orderVersion").asLong(), "the version the fill produced");
        assertEquals(n + 1, version(orderId));

        MockHttpServletResponse cancel = execute(
                "{\"type\":\"OrderCancelRequestCmd\",\"commandId\":\"" + java.util.UUID.randomUUID() + "\",\"apiVersion\":\"1.0.0\",\"orderId\":\"" + orderId + "\",\"expectedOrderVersion\":" + (n + 1) + "}");
        assertEquals(200, cancel.getStatus(), cancel.getContentAsString());
        assertEquals(n + 2, body(cancel).get("orderVersion").asLong());
        assertEquals(n + 2, orderEventRepository.findByOrderIdOrderByVersionAsc(orderId).getLast().getVersion(),
                "orderVersion is the event the command wrote");
    }

    /** AC-2: a stale version over REST is refused with 400, changes nothing, and is logged REFUSED. */
    @Test
    void staleVersionIsRefusedOverRest() throws Exception {
        String orderId = createLiveOrder();
        long n = version(orderId);
        int events = orderEventRepository.findByOrderIdOrderByVersionAsc(orderId).size();

        MockHttpServletResponse refused = execute(fillJson(orderId, orderId + "-E1", "10", n - 1));

        assertEquals(400, refused.getStatus(), refused.getContentAsString());
        JsonNode result = body(refused);
        assertEquals("FAILED", result.get("status").asString());
        assertNamesBoth(result.get("message").asString(), n - 1, n);
        assertTrue(result.get("orderVersion") == null || result.get("orderVersion").isNull(), "no version on a refusal");
        assertEquals(n, version(orderId), "the order is unchanged");
        assertEquals(events, orderEventRepository.findByOrderIdOrderByVersionAsc(orderId).size(), "no event");
        assertEquals(0, executionCount(orderId));
        List<CommandLogEntry> refusals = commandLog.findByOrderIdOrderByReceivedAtAscIdAsc(orderId).stream()
                .filter(e -> e.getOutcome() == CommandOutcome.REFUSED).toList();
        assertEquals(1, refusals.size(), "one REFUSED row");
        assertNamesBoth(refusals.getFirst().getReason(), n - 1, n);

        // A lifecycle command is refused the same way.
        MockHttpServletResponse cancel = execute(
                "{\"type\":\"OrderCancelRequestCmd\",\"commandId\":\"" + java.util.UUID.randomUUID() + "\",\"apiVersion\":\"1.0.0\",\"orderId\":\"" + orderId + "\",\"expectedOrderVersion\":" + (n - 1) + "}");
        assertEquals(400, cancel.getStatus(), cancel.getContentAsString());
        assertNamesBoth(body(cancel).get("message").asString(), n - 1, n);
        assertEquals(n, version(orderId), "the cancel request changed nothing");
        assertEquals(events, orderEventRepository.findByOrderIdOrderByVersionAsc(orderId).size(), "no event");
    }

    /**
     * AC-3: a stale version over Kafka is refused and not retried; the current version applies. The
     * stale command here is a fill, a fact of the venue, so since SPEC-0135 its refusal is kept on the
     * dead-letter topic and not only acknowledged. Since SPEC-0149 it holds the order there, so the
     * operator releases it before the venue sends the fill again.
     */
    @Test
    void staleVersionIsRefusedOverKafka() throws Exception {
        String orderId = createLiveOrder();
        long n = version(orderId);
        double refusedBefore = consumed("refused");

        var stale = fill(orderId + "-K1", orderId, "10");
        stale.setHeader(header(n - 1));
        var refused = send(orderId, stale);
        awaitUntil(() -> commandLog.findByOrderIdOrderByReceivedAtAscIdAsc(orderId).stream()
                .anyMatch(e -> e.getOutcome() == CommandOutcome.REFUSED), "the stale fill was refused");

        assertEquals(0, executionCount(orderId), "not applied");
        assertEquals(n, version(orderId));
        assertEquals(1.0, consumed("refused") - refusedBefore, "counted as refused, once: not retried");
        CommandLogEntry logged = commandLog.findByOrderIdOrderByReceivedAtAscIdAsc(orderId).stream()
                .filter(e -> e.getOutcome() == CommandOutcome.REFUSED).findFirst().orElseThrow();
        assertNamesBoth(logged.getReason(), n - 1, n);
        assertEquals(1, deadLetters(deadLetterTopics.topicFor(commandTopic), orderId),
                "the refused fill is kept for an operator, once (SPEC-0135)");

        heldKeys.release(new org.omslab.core.service.command.RecordPosition(refused.topic(), refused.partition(), refused.offset()));

        var current = fill(orderId + "-K1", orderId, "10");
        current.setHeader(header(n));
        send(orderId, current);
        awaitUntil(() -> executionCount(orderId) == 1, "the fill with the current version applied");
        assertEquals(n + 1, version(orderId));
    }

    /** AC-4: without an expected version a command applies to an order of any version. */
    @Test
    void noExpectedVersionAppliesAsBefore() throws Exception {
        String orderId = createLiveOrder();
        for (int i = 1; i <= 3; i++) {
            assertEquals(201, postFill(orderId + "-N" + i, orderId, "10", null));
        }
        assertEquals(5, version(orderId), "an order at version 5");

        assertEquals(201, postFill(orderId + "-N4", orderId, "10", null), "applies without an expected version");
        assertEquals(6, version(orderId));
    }

    /** AC-5: a resent lifecycle command is a duplicate, not a version mismatch. */
    @Test
    void aDuplicateIsReportedAsADuplicate() throws Exception {
        String orderId = createLiveOrder();
        long n = version(orderId);
        String command = "{\"type\":\"OrderCancelRequestCmd\",\"apiVersion\":\"1.0.0\",\"orderId\":\"" + orderId
                + "\",\"commandId\":\"C-" + UUID.randomUUID() + "\",\"expectedOrderVersion\":" + n + "}";

        assertEquals(200, execute(command).getStatus());
        MockHttpServletResponse again = execute(command);

        assertEquals(409, again.getStatus(), again.getContentAsString());
        assertTrue(again.getContentAsString().contains("urn:oms:error:duplicate-command"), again.getContentAsString());
    }

    /** AC-6: a create expects no version: absent or 0 creates at version 1; anything else is refused. */
    @Test
    void createExpectsNoVersion() throws Exception {
        MockHttpServletResponse absent = execute(createJson("CL-" + UUID.randomUUID(), null));
        assertEquals(201, absent.getStatus(), absent.getContentAsString());
        assertEquals(1, body(absent).get("orderVersion").asLong());

        MockHttpServletResponse zero = execute(createJson("CL-" + UUID.randomUUID(), 0L));
        assertEquals(201, zero.getStatus(), zero.getContentAsString());
        assertEquals(1, body(zero).get("orderVersion").asLong());

        String clOrdId = "CL-" + UUID.randomUUID();
        MockHttpServletResponse three = execute(createJson(clOrdId, 3L));
        assertEquals(400, three.getStatus(), three.getContentAsString());
        assertNamesBoth(body(three).get("message").asString(), 3, 0);
        assertEquals(0, jdbc.queryForObject("select count(*) from orders where cl_ord_id = ?", Integer.class, clOrdId),
                "no order was created");
    }

    // --- helpers -------------------------------------------------------------------------------

    private MockHttpServletResponse execute(String json) throws Exception {
        return mockMvc().perform(post("/api/command/execute").contentType(MediaType.APPLICATION_JSON).content(json))
                .andReturn().getResponse();
    }

    private static JsonNode body(MockHttpServletResponse response) throws Exception {
        return JSON.readTree(response.getContentAsString());
    }

    private long version(String orderId) {
        return orderRepository.findByOrderId(orderId).orElseThrow().getVersion();
    }

    private static String fillJson(String orderId, String execId, String qty, long expectedOrderVersion) {
        return "{\"type\":\"ExecutionCreateCmd\",\"commandId\":\"" + java.util.UUID.randomUUID() + "\",\"apiVersion\":\"1.0.0\",\"expectedOrderVersion\":" + expectedOrderVersion + ","
                + "\"execution\":{\"symbol\":\"AAPL\",\"execId\":\"" + execId + "\",\"orderId\":\"" + orderId + "\","
                + "\"lastQty\":" + qty + ",\"lastPx\":170,\"execType\":\"F\",\"lastMkt\":\"XSIM\"}}";
    }

    private static String createJson(String clOrdId, Long expectedOrderVersion) {
        return "{\"type\":\"OrderCreateCmd\",\"apiVersion\":\"1.0.0\""
                + (expectedOrderVersion != null ? ",\"expectedOrderVersion\":" + expectedOrderVersion : "")
                + ",\"order\":{\"sessionId\":\"SES-EXP\",\"clOrdId\":\"" + clOrdId + "\",\"account\":\"ACC-EXP\","
                + "\"symbol\":\"AAPL\",\"side\":\"BUY\",\"ordType\":\"LIMIT\",\"price\":170,\"orderQty\":100,"
                + "\"timeInForce\":\"DAY\"}}";
    }

    private static CommandHeader header(long expectedOrderVersion) {
        return CommandHeader.newBuilder()
                .setCommandId(UUID.randomUUID().toString())
                .setSentAt(Instant.now())
                .setProducer("it-expected")
                .setExpectedOrderVersion(expectedOrderVersion)
                .build();
    }

    private static void assertNamesBoth(String text, long expected, long actual) {
        assertTrue(text != null && text.contains("Expected version " + expected) && text.contains("version " + actual),
                "names expected " + expected + " and actual " + actual + ": " + text);
    }

    private double consumed(String outcome) {
        var counter = meterRegistry.find("oms.commands.consumed").tag("type", "ExecutionCreateCmd").tag("outcome", outcome).counter();
        return counter == null ? 0 : counter.count();
    }

    private static int deadLetters(String topic, String key) {
        Map<String, Object> config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "it-dlt-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class);
        int count = 0;
        try (KafkaConsumer<String, byte[]> consumer = new KafkaConsumer<>(config)) {
            consumer.subscribe(List.of(topic));
            // nothing expected: read to the end, then watch (SPEC-0091 R2)
            TestWindows.QuietWatch watch = new TestWindows.QuietWatch(consumer, TestWindows.QUIET);
            do {
                for (var record : consumer.poll(Duration.ofMillis(250))) {
                    if (key.equals(record.key())) {
                        count++;
                    }
                }
            } while (watch.keepReading());
        }
        return count;
    }
}
