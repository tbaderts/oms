package org.omslab.core.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.omslab.common.model.msg.ExecutionCreateCmd;
import org.omslab.common.model.msg.OrderCreateCmd;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.mock.web.MockHttpServletResponse;

import com.jayway.jsonpath.JsonPath;

import io.micrometer.core.instrument.MeterRegistry;

/**
 * SPEC-0150: a command string longer than its column is refused at the boundary, over REST and over
 * Kafka, and a data exception of the database that gets past it is dead-lettered without a retry.
 *
 * <p>In the spied world (SPEC-0113), for the task that raises the data exception.
 */
class CommandStringLimitsIntegrationTest extends AbstractSpiedWorldIntegrationTest {

    private static final String DLT = COMMAND_TOPIC + ".oms-core.DLT";
    /** The criteria's own bound (AC-4, AC-5): measured in the database and in the topics, not by the test's waits. */
    private static final Duration AT_ONCE = Duration.ofSeconds(5);

    @Autowired JdbcTemplate jdbc;
    @Autowired MeterRegistry meterRegistry;

    /** AC-1. */
    @Test
    void aRefusedCreateWritesNothing() throws Exception {
        String clOrdId = padded(256);

        MockHttpServletResponse answer = postCreate(clOrdId);

        assertThat(answer.getStatus()).isEqualTo(400);
        assertThat((String) JsonPath.read(answer.getContentAsString(), "$.errors['order.clOrdId'][0]")).contains("255");
        assertThat(count("select count(*) from orders where cl_ord_id = ?", clOrdId)).isZero();
        assertThat(count("select count(*) from order_events where order_snapshot ->> 'clOrdId' = ?", clOrdId)).isZero();
        assertThat(count("select count(*) from outbox where order_payload ->> 'clOrdId' = ?", clOrdId)).isZero();
    }

    /** AC-2. */
    @Test
    void aClOrdIdAtTheLimitIsStoredUnchanged() throws Exception {
        String clOrdId = padded(255);

        MockHttpServletResponse answer = postCreate(clOrdId);

        assertThat(answer.getStatus()).as(answer.getContentAsString()).isEqualTo(201);
        assertThat(count("select count(*) from orders where cl_ord_id = ?", clOrdId)).isEqualTo(1);
    }

    /** AC-4: one attempt, its REFUSED row, no dead letter, and the partition moves on. */
    @Test
    void anOverLongClientRequestOverKafkaIsRefusedOnce() throws Exception {
        String key = "KEY-" + UUID.randomUUID();
        String refusedId = "CMD-" + UUID.randomUUID();
        String goodClOrdId = "CL-" + UUID.randomUUID();
        double refusedBefore = consumed("OrderCreateCmd", "refused");
        double failedBefore = consumed("OrderCreateCmd", "failed");

        send(key, create(refusedId, "CL-" + UUID.randomUUID(), "t".repeat(256)));
        send(key, create("CMD-" + UUID.randomUUID(), goodClOrdId, "t".repeat(255)));
        awaitUntil(() -> count("select count(*) from orders where cl_ord_id = ?", goodClOrdId) == 1, "the next create applied");

        List<Map<String, Object>> logged = jdbc.queryForList(
                "select outcome, reason, received_at from command_log where command_id = ?", refusedId);
        assertThat(logged).as("one attempt").singleElement().satisfies(row -> {
            assertThat(row.get("outcome")).isEqualTo("REFUSED");
            assertThat((String) row.get("reason")).startsWith("Validation failed: ").contains("order.text").contains("255");
        });
        // The consumer's own clock: when it received the refused record, and when the next order was made.
        assertThat(jdbc.queryForObject("""
                select extract(epoch from (o.order_received_time - l.received_at)) from orders o, command_log l
                where o.cl_ord_id = ? and l.command_id = ?
                """, Double.class, goodClOrdId, refusedId)).isBetween(0.0, (double) AT_ONCE.toSeconds());
        assertThat(consumed("OrderCreateCmd", "refused")).isEqualTo(refusedBefore + 1);
        assertThat(consumed("OrderCreateCmd", "failed")).isEqualTo(failedBefore);
        assertThat(deadLetters(key, 0, TestWindows.QUIET)).as("acknowledged").isEmpty();
    }

    /** AC-5: a fact of the venue is kept, as every refused one (SPEC-0135), and nothing of it is applied. */
    @Test
    void anOverLongFillOverKafkaIsDeadLetteredAtOnce() throws Exception {
        String orderId = createLiveOrder();
        ExecutionCreateCmd fill = fill("E".repeat(256), orderId, "10");
        String commandId = fill.getHeader().getCommandId();

        var sent = send(orderId, fill);

        List<ConsumerRecord<String, byte[]>> dead = deadLetters(orderId, 1, TIMEOUT);
        assertThat(dead).as("one dead letter").hasSize(1);
        assertThat(Duration.ofMillis(dead.getFirst().timestamp() - sent.timestamp())).isLessThan(AT_ONCE);
        assertThat(header(dead.getFirst(), KafkaHeaders.DLT_EXCEPTION_CAUSE_FQCN))
                .isEqualTo("org.omslab.core.config.VenueFactRefusedException");
        assertThat(header(dead.getFirst(), KafkaHeaders.DLT_EXCEPTION_MESSAGE)).contains("execution.execId").contains("255");
        assertThat(jdbc.queryForList("select outcome from command_log where command_id = ?", String.class, commandId))
                .as("one delivery").containsExactly("REFUSED");
        assertThat(executionCount(orderId)).isZero();
    }

    /** A venue's reject is applied whatever the length of its explanation, which is cut (FR-011). */
    @Test
    void aRejectWithALongTextIsAppliedWithTheTextCut() throws Exception {
        String orderId = createLiveOrder();

        send(orderId, new org.omslab.common.model.msg.OrderRejectCmd(TestCommands.header(), orderId, "t".repeat(300)));

        awaitUntil(() -> state(orderId) == org.omslab.common.model.State.REJ, orderId + " REJ");
        assertThat(orderRepository.findByOrderId(orderId).orElseThrow().getRejectReason()).isEqualTo("t".repeat(255));
        assertThat(count("select count(*) from held_command_keys where record_key = ?", orderId)).isZero();
    }

    /** AC-8: what validation missed and the database refuses for its form is not retried. */
    @Test
    void aDataExceptionIsDeadLetteredOnItsFirstFailure() throws Exception {
        String orderId = createLiveOrder();
        String execId = orderId + "-E1";
        AtomicInteger calls = new AtomicInteger();
        doAnswer(invocation -> {
            calls.incrementAndGet();
            throw new DataIntegrityViolationException("could not execute statement",
                    new SQLException("value too long for type character varying(255)", "22001"));
        }).when(stageOrderExecution).execute(argThat(
                context -> context != null && context.getExecution() != null && execId.equals(context.getExecution().getExecId())));

        var sent = send(orderId, fill(execId, orderId, "10"));

        List<ConsumerRecord<String, byte[]>> dead = deadLetters(orderId, 1, TIMEOUT);
        assertThat(dead).as("one dead letter").hasSize(1);
        assertThat(Duration.ofMillis(dead.getFirst().timestamp() - sent.timestamp())).isLessThan(AT_ONCE);
        assertThat(header(dead.getFirst(), KafkaHeaders.DLT_EXCEPTION_MESSAGE)).contains("could not execute statement");
        assertThat(calls.get()).as("one delivery").isEqualTo(1);
        assertThat(executionCount(orderId)).isZero();
    }

    // --- helpers -------------------------------------------------------------------------------

    /** A clOrdId of its own of this length. */
    private static String padded(int length) {
        String id = "CL-" + UUID.randomUUID() + "-";
        return id + "x".repeat(length - id.length());
    }

    private MockHttpServletResponse postCreate(String clOrdId) throws Exception {
        return mockMvc().perform(post("/api/command/execute").contentType(MediaType.APPLICATION_JSON).content(
                "{\"type\":\"OrderCreateCmd\",\"commandId\":\"" + UUID.randomUUID() + "\",\"order\":{\"sessionId\":\"SES-LEN\",\"clOrdId\":\""
                        + clOrdId + "\",\"account\":\"ACC-PRJ\",\"symbol\":\"AAPL\",\"side\":\"BUY\",\"ordType\":\"LIMIT\","
                        + "\"timeInForce\":\"DAY\",\"orderQty\":100,\"price\":170}}")).andReturn().getResponse();
    }

    private static OrderCreateCmd create(String commandId, String clOrdId, String text) {
        return new OrderCreateCmd(TestCommands.header(commandId), org.omslab.common.model.msg.Order.newBuilder()
                .setClOrdId(clOrdId)
                .setSessionId("SES-LEN")
                .setAccount("ACC-PRJ")
                .setSymbol("AAPL")
                .setSide(org.omslab.common.model.msg.Side.BUY)
                .setOrdType(org.omslab.common.model.msg.OrdType.LIMIT)
                .setPrice(new BigDecimal("170.00000000"))
                .setOrderQty(new BigDecimal("100.00000000"))
                .setText(text)
                .build());
    }

    private int count(String sql, String value) {
        return jdbc.queryForObject(sql, Integer.class, value);
    }

    private double consumed(String type, String outcome) {
        var counter = meterRegistry.find("oms.commands.consumed").tag("type", type).tag("outcome", outcome).counter();
        return counter == null ? 0.0 : counter.count();
    }

    private static String header(ConsumerRecord<?, ?> record, String key) {
        return new String(record.headers().lastHeader(key).value(), StandardCharsets.UTF_8);
    }

    /**
     * The key's dead letters: reads until {@code expected} have arrived and {@link TestWindows#SETTLE}
     * more; with {@code expected} 0 to the topic's end and then for {@code wait}.
     */
    private static List<ConsumerRecord<String, byte[]>> deadLetters(String key, int expected, Duration wait) {
        Map<String, Object> config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "it-limits-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class);
        List<ConsumerRecord<String, byte[]>> found = new ArrayList<>();
        try (KafkaConsumer<String, byte[]> consumer = new KafkaConsumer<>(config)) {
            consumer.subscribe(List.of(DLT));
            if (expected == 0) {
                TestWindows.QuietWatch watch = new TestWindows.QuietWatch(consumer, wait);
                do {
                    collect(consumer, key, found);
                } while (watch.keepReading());
                return found;
            }
            long deadline = System.nanoTime() + wait.toNanos();
            while (System.nanoTime() < deadline && found.size() < expected) {
                collect(consumer, key, found);
            }
            long settled = System.nanoTime() + TestWindows.SETTLE.toNanos();
            while (System.nanoTime() < settled) {
                collect(consumer, key, found);
            }
        }
        return found;
    }

    private static void collect(KafkaConsumer<String, byte[]> consumer, String key, List<ConsumerRecord<String, byte[]>> found) {
        for (ConsumerRecord<String, byte[]> record : consumer.poll(Duration.ofMillis(100))) {
            if (key.equals(record.key())) {
                found.add(record);
            }
        }
    }
}
