package org.example.oms.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.example.common.model.State;
import org.example.common.model.msg.ExecutionCreateCmd;
import org.example.common.model.msg.OrderAcceptCmd;
import org.example.common.model.msg.OrderCancelCmd;
import org.example.common.model.msg.OrderCancelRejectCmd;
import org.example.common.model.msg.OrderExpireCmd;
import org.example.common.model.msg.OrderRejectCmd;
import org.example.common.model.msg.OrderReplaceCmd;
import org.example.kafka.errors.DeadLetterMetrics;
import org.example.oms.model.CommandLogEntry;
import org.example.oms.model.CommandOutcome;
import org.example.oms.repository.CommandLogRepository;
import org.example.oms.repository.OrderEventRepository;
import org.example.oms.security.OmsRole;
import org.example.oms.testsupport.TestJwtIssuer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.jayway.jsonpath.JsonPath;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * SPEC-0135: a fact the venue reports (here a fill) that oms-core refuses is not acknowledged and
 * forgotten. Over Kafka it is written to the command dead-letter topic at once, with its original
 * bytes and the reason, and an operator can redrive it. A repeat of an applied fill, and a refusal
 * over REST, are answered as refusals and not dead-lettered.
 */
class VenueFactRefusalIntegrationTest extends AbstractFillFlowIntegrationTest {

    private static final String OPS = TestJwtIssuer.shared().bearer("ops-1", OmsRole.OPS);
    private static final String REDRIVE = "/api/command/admin/dead-letters/{topic}/records/{partition}/{offset}/redrive";
    private static final String KEPT = "VenueFactRefusedException";

    @Autowired OrderEventRepository orderEventRepository;
    @Autowired CommandLogRepository commandLogRepository;
    @Autowired MeterRegistry meterRegistry;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Value("${kafka.error-policy.retry-for}") Duration retryFor;

    private String dlt;

    @BeforeEach
    void deadLetterTopic() {
        dlt = commandTopic + ".oms-core.DLT";
    }

    /** AC-1, AC-7: the fill after the OMS's own expiry, the case of finding R-5. */
    @Test
    void fillOnAnExpiredOrderIsDeadLetteredAtOnce() throws Exception {
        String orderId = expiredOrder();
        String sentinelOrder = createLiveOrder();
        int events = events(orderId);
        double keptBefore = deadLettered(KEPT);
        double refusedBefore = consumed("ExecutionCreateCmd", "refused");
        double failedBefore = consumed("ExecutionCreateCmd", "failed");
        ExecutionCreateCmd fill = fill(orderId + "-E1", orderId, "10");
        String commandId = fill.getHeader().getCommandId();

        RecordMetadata where = send(orderId, fill);
        // On the refused fill's partition and behind it; under its own key, which is not held (SPEC-0149).
        ExecutionCreateCmd behind = fill(sentinelOrder + "-E1", sentinelOrder, "10");
        sendTo(where.partition(), sentinelOrder, behind);
        awaitUntil(() -> executionCount(sentinelOrder) == 1, "the command behind the refused fill applied");

        List<ConsumerRecord<String, byte[]>> dead = deadLetters(orderId, 1, TIMEOUT);
        assertThat(dead).as("one dead letter for the refused fill").hasSize(1);
        ConsumerRecord<String, byte[]> record = dead.getFirst();
        assertThat(record.value()).as("the original bytes")
                .isEqualTo(readAt(commandTopic, where.partition(), where.offset()).value());
        assertThat(record.partition()).isEqualTo(where.partition());
        assertThat(header(record, KafkaHeaders.DLT_ORIGINAL_TOPIC)).isEqualTo(commandTopic);
        assertThat(header(record, KafkaHeaders.DLT_EXCEPTION_MESSAGE))
                .contains("ExecutionCreateCmd refused").contains("Order must be in LIVE state");
        assertThat(header(record, KafkaHeaders.DLT_EXCEPTION_CAUSE_FQCN))
                .isEqualTo("org.example.oms.config.VenueFactRefusedException");

        assertThat(executionCount(orderId)).as("nothing applied").isZero();
        assertThat(events(orderId)).as("no event").isEqualTo(events);
        assertThat(state(orderId)).isEqualTo(State.EXP);
        List<CommandLogEntry> logged = logOf(orderId, commandId);
        assertThat(logged).as("one attempt").hasSize(1);
        assertThat(logged.getFirst().getOutcome()).isEqualTo(CommandOutcome.REFUSED);
        assertThat(logged.getFirst().getReason()).contains("Order must be in LIVE state");
        // The listener's own clock, so the test's sends and waits are not in the measure: a back-off
        // would have held the command behind for the retry window before the listener saw it.
        CommandLogEntry next = logOf(sentinelOrder, behind.getHeader().getCommandId()).getFirst();
        assertThat(next.getOutcome()).isEqualTo(CommandOutcome.APPLIED);
        assertThat(Duration.between(logged.getFirst().getReceivedAt(), next.getReceivedAt()))
                .as("the partition moved on without a back-off").isLessThan(retryFor);

        assertThat(deadLettered(KEPT)).as("kafka.dead.letters{exception=" + KEPT + "}").isEqualTo(keptBefore + 1);
        assertThat(consumed("ExecutionCreateCmd", "refused")).isEqualTo(refusedBefore + 1);
        assertThat(consumed("ExecutionCreateCmd", "failed")).as("a refusal, not a failed attempt").isEqualTo(failedBefore);
    }

    /** AC-2: the other case of R-5. */
    @Test
    void overfillIsDeadLettered() throws Exception {
        String orderId = createLiveOrder();

        send(orderId, fill(orderId + "-E1", orderId, "150"));

        List<ConsumerRecord<String, byte[]>> dead = deadLetters(orderId, 1, TIMEOUT);
        assertThat(dead).hasSize(1);
        assertThat(header(dead.getFirst(), KafkaHeaders.DLT_EXCEPTION_MESSAGE)).contains("exceed orderQty");
        assertThat(executionCount(orderId)).isZero();
        assertThat(cumQty(orderId)).as("cumQty unchanged").isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(state(orderId)).isEqualTo(State.LIVE);
    }

    /**
     * AC-3, end to end for the five other kept types: on an expired order every lifecycle answer of
     * the venue is refused by the order's state, and each is kept. An order of its own for each: the
     * first one kept would hold the others of its order (SPEC-0149).
     */
    @Test
    void refusedLifecycleFactsOfTheVenueAreDeadLettered() throws Exception {
        Map<String, org.apache.avro.specific.SpecificRecord> facts = new java.util.LinkedHashMap<>();
        String late = "LATE-" + UUID.randomUUID() + "-";
        facts.put("OrderAcceptCmd", new OrderAcceptCmd(TestCommands.header(late + "ACK"), expiredOrder()));
        facts.put("OrderRejectCmd", new OrderRejectCmd(TestCommands.header(late + "REJ"), expiredOrder(), "Unknown symbol"));
        facts.put("OrderCancelCmd", new OrderCancelCmd(TestCommands.header(late + "CXL"), expiredOrder(), "Cancelled by the venue"));
        facts.put("OrderCancelRejectCmd",
                new OrderCancelRejectCmd(TestCommands.header(late + "CXLREJ"), expiredOrder(), "Too late to cancel"));
        facts.put("OrderReplaceCmd", new OrderReplaceCmd(TestCommands.header(late + "REPL"), expiredOrder(), null));

        for (Map.Entry<String, org.apache.avro.specific.SpecificRecord> fact : facts.entrySet()) {
            String type = fact.getKey();
            String orderId = (String) fact.getValue().get(fact.getValue().getSchema().getField("orderId").pos());
            int events = events(orderId);

            send(orderId, fact.getValue());

            List<ConsumerRecord<String, byte[]>> dead = deadLetters(orderId, 1, TIMEOUT);
            assertThat(dead).as("one dead letter for " + type).hasSize(1);
            assertThat(header(dead.getFirst(), KafkaHeaders.DLT_EXCEPTION_CAUSE_FQCN))
                    .isEqualTo("org.example.oms.config.VenueFactRefusedException");
            assertThat(header(dead.getFirst(), KafkaHeaders.DLT_EXCEPTION_MESSAGE)).contains(type + " refused: ");
            assertThat(commandLogRepository.findByOrderIdOrderByReceivedAtAscIdAsc(orderId).stream()
                    .filter(entry -> entry.getCommandId() != null && entry.getCommandId().startsWith(late)))
                    .as("one attempt").singleElement().satisfies(entry -> {
                        assertThat(entry.getType()).isEqualTo(type);
                        assertThat(entry.getOutcome()).isEqualTo(CommandOutcome.REFUSED);
                        assertThat(entry.getReason()).isNotBlank();
                    });
            assertThat(state(orderId)).isEqualTo(State.EXP);
            assertThat(events(orderId)).as("no event").isEqualTo(events);
        }
    }

    /** AC-9: one WARN line says what was refused, why and where it went; nothing is logged as an error. */
    @Test
    void oneWarnLineAndNoError() throws Exception {
        String orderId = expiredOrder();
        Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.start();
        root.addAppender(logs);
        try {
            send(orderId, fill(orderId + "-E1", orderId, "10"));
            assertThat(deadLetters(orderId, 1, TIMEOUT)).hasSize(1);
        } finally {
            root.detachAppender(logs);
        }
        List<ILoggingEvent> events = List.copyOf(logs.list);

        assertThat(events.stream()
                .filter(e -> e.getLevel() == Level.WARN)
                .map(ILoggingEvent::getFormattedMessage)
                .filter(m -> m.contains("ExecutionCreateCmd") && m.contains(orderId)
                        && m.contains("Order must be in LIVE state") && m.contains(dlt)))
                .as("the one line that names type, order, reason and dead-letter topic").hasSize(1);
        assertThat(events.stream()
                .filter(e -> e.getLevel() == Level.ERROR)
                .filter(e -> e.getFormattedMessage().contains(orderId)
                        || e.getLoggerName().startsWith("org.example.oms.config")
                        || e.getLoggerName().startsWith("org.springframework.kafka"))
                .map(e -> e.getLoggerName() + ": " + e.getFormattedMessage()))
                .as("a refused fact is not an error").isEmpty();
    }

    /** AC-4: a fill that was applied is a repeat when it comes again, whatever the order's state by now. */
    @Test
    void repeatsAreAcknowledged() throws Exception {
        String orderId = createLiveOrder();
        ExecutionCreateCmd fill = fill(orderId + "-E1", orderId, "100");
        String commandId = fill.getHeader().getCommandId();
        send(orderId, fill);
        awaitUntil(() -> state(orderId) == State.FILLED, orderId + " FILLED");

        // The same record again, then the same fill under another commandId. The order is FILLED, so
        // the state check alone would refuse both as "not LIVE".
        send(orderId, fill);
        ExecutionCreateCmd resent = fill(orderId + "-E1", orderId, "100");
        String resentId = resent.getHeader().getCommandId();
        send(orderId, resent);
        awaitUntil(() -> logOf(orderId, commandId).size() == 2 && logOf(orderId, resentId).size() == 1,
                "both repeats logged");

        assertThat(logOf(orderId, commandId)).extracting(CommandLogEntry::getOutcome)
                .containsExactly(CommandOutcome.APPLIED, CommandOutcome.REFUSED);
        assertThat(logOf(orderId, commandId).getLast().getReason()).containsIgnoringCase("duplicate");
        CommandLogEntry second = logOf(orderId, resentId).getFirst();
        assertThat(second.getOutcome()).isEqualTo(CommandOutcome.REFUSED);
        assertThat(second.getReason()).contains("Execution already applied");
        assertThat(deadLetters(orderId, 0, TestWindows.QUIET)).as("repeats are not dead-lettered").isEmpty();
        assertThat(jdbc.queryForObject("select count(*) from held_command_keys where record_key = ?", Integer.class, orderId))
                .as("and hold nothing (SPEC-0149 AC-10)").isZero();
        assertThat(executionCount(orderId)).isEqualTo(1);
        assertThat(cumQty(orderId)).isEqualByComparingTo("100");
    }

    /**
     * AC-5: over REST the caller has the answer and keeps the fact; nothing is dead-lettered. A
     * refused fill is a 400; one whose execId is stored is a 409 duplicate that says so (SPEC-0145).
     */
    @Test
    void restRefusalIsAnsweredAndNotDeadLettered() throws Exception {
        String expired = expiredOrder();

        MockHttpServletResponse late = postFillAnswer(expired + "-E1", expired, "10");

        assertThat(late.getStatus()).isEqualTo(400);
        assertThat((String) JsonPath.read(late.getContentAsString(), "$.status")).isEqualTo("FAILED");
        assertThat((String) JsonPath.read(late.getContentAsString(), "$.message"))
                .isEqualTo("Execution processing failed: Order must be in LIVE state for execution, current state: EXP");

        String filled = createLiveOrder();
        assertThat(postFillAnswer(filled + "-E1", filled, "100").getStatus()).isEqualTo(201);
        MockHttpServletResponse repeat = postFillAnswer(filled + "-E1", filled, "100");

        assertThat(repeat.getStatus()).isEqualTo(409);
        assertThat((String) JsonPath.read(repeat.getContentAsString(), "$.type")).isEqualTo("urn:oms:error:duplicate-command");
        assertThat((String) JsonPath.read(repeat.getContentAsString(), "$.detail")).contains("Execution already applied");
        assertThat(executionCount(filled)).isEqualTo(1);

        assertThat(deadLetters(expired, 0, TestWindows.QUIET)).as("REST refusals are not dead-lettered").isEmpty();
        assertThat(deadLetters(filled, 0, TestWindows.QUIET)).isEmpty();
    }

    /**
     * AC-6: the operator's path. The fill outran its accept, which is held behind it (SPEC-0149). Redriven,
     * the fill is refused again and lines up behind the accept; then the accept and the fill are applied.
     */
    @Test
    void redriveAppliesOnceTheCauseIsGone() throws Exception {
        String orderId = createOrder(null, "ACC-PRJ", "CL-" + UUID.randomUUID());
        ExecutionCreateCmd fill = fill(orderId + "-E1", orderId, "10");
        String commandId = fill.getHeader().getCommandId();
        send(orderId, fill);
        ConsumerRecord<String, byte[]> dead = deadLetters(orderId, 1, TIMEOUT).getFirst();
        assertThat(header(dead, KafkaHeaders.DLT_EXCEPTION_MESSAGE)).contains("current state: UNACK");
        send(orderId, new OrderAcceptCmd(TestCommands.header(), orderId));
        ConsumerRecord<String, byte[]> accept = deadLetters(orderId, 2, TIMEOUT).getLast();
        assertThat(header(accept, "dlt-held-behind")).startsWith(commandTopic + "/");

        assertThat(redrive(accept.partition(), accept.offset()).getStatus()).as("not before the fill").isEqualTo(422);
        assertThat(redrive(dead.partition(), dead.offset()).getStatus()).isEqualTo(200);
        ConsumerRecord<String, byte[]> again = deadLetters(orderId, 3, TIMEOUT).getLast();
        MockHttpServletResponse accepted = redrive(accept.partition(), accept.offset());
        assertThat(accepted.getStatus()).as(accepted.getContentAsString()).isEqualTo(200);
        awaitUntil(() -> state(orderId) == State.LIVE, orderId + " LIVE");
        awaitUntil(() -> redrive(again.partition(), again.offset()).getStatus() == 200, "the fill redriven once the accept was handled");

        awaitUntil(() -> executionCount(orderId) == 1, "the redriven fill applied");
        Thread.sleep(TestWindows.SETTLE.toMillis());
        assertThat(executionCount(orderId)).as("applied once").isEqualTo(1);
        assertThat(cumQty(orderId)).isEqualByComparingTo("10");
        assertThat(logOf(orderId, commandId)).extracting(CommandLogEntry::getOutcome)
                .containsExactly(CommandOutcome.REFUSED, CommandOutcome.REFUSED, CommandOutcome.APPLIED);
        assertThat(deadLetters(orderId, 3, TIMEOUT)).as("no further dead letter").hasSize(3);
    }

    /** AC-6: redriven while the cause is still there, the fact is refused and kept again. */
    @Test
    void redriveWhileStillRefusedIsDeadLetteredAgain() throws Exception {
        String orderId = createOrder(null, "ACC-PRJ", "CL-" + UUID.randomUUID());
        ExecutionCreateCmd fill = fill(orderId + "-E1", orderId, "10");
        String commandId = fill.getHeader().getCommandId();
        send(orderId, fill);
        ConsumerRecord<String, byte[]> dead = deadLetters(orderId, 1, TIMEOUT).getFirst();

        assertThat(redrive(dead.partition(), dead.offset()).getStatus()).isEqualTo(200);

        List<ConsumerRecord<String, byte[]>> both = deadLetters(orderId, 2, TIMEOUT);
        assertThat(both).as("a second dead letter").hasSize(2);
        assertThat(both.getLast().value()).isEqualTo(dead.value());
        assertThat(executionCount(orderId)).isZero();
        assertThat(state(orderId)).isEqualTo(State.UNACK);
        assertThat(logOf(orderId, commandId)).extracting(CommandLogEntry::getOutcome)
                .containsExactly(CommandOutcome.REFUSED, CommandOutcome.REFUSED);
    }

    // --- helpers -------------------------------------------------------------------------------

    /** A LIVE order that the OMS then expired, as its expiry step does. */
    private String expiredOrder() throws Exception {
        String orderId = createLiveOrder();
        send(orderId, new OrderExpireCmd(TestCommands.header(), orderId, "expired by the test"));
        awaitUntil(() -> state(orderId) == State.EXP, orderId + " EXP");
        return orderId;
    }

    private MockHttpServletResponse postFillAnswer(String execId, String orderId, String lastQty) throws Exception {
        return mockMvc()
                .perform(post("/api/command/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"ExecutionCreateCmd\",\"commandId\":\"" + java.util.UUID.randomUUID() + "\",\"version\":\"1.0.0\",\"execution\":{"
                                + "\"symbol\":\"AAPL\",\"execId\":\"" + execId + "\",\"orderId\":\"" + orderId + "\","
                                + "\"lastQty\":" + lastQty + ",\"lastPx\":170,\"execType\":\"F\",\"lastMkt\":\"XSIM\"}}"))
                .andReturn()
                .getResponse();
    }

    /** As an operator would: the real filter chain and an ops token. */
    private MockHttpServletResponse redrive(int partition, long offset) {
        MockMvc operator = MockMvcBuilders.webAppContextSetup(webApplicationContext).apply(springSecurity()).build();
        try {
            return operator.perform(post(REDRIVE, dlt, partition, offset).header("Authorization", OPS)).andReturn().getResponse();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private int events(String orderId) {
        return orderEventRepository.findByOrderIdOrderByVersionAsc(orderId).size();
    }

    private BigDecimal cumQty(String orderId) {
        BigDecimal cumQty = orderRepository.findByOrderId(orderId).orElseThrow().getCumQty();
        return cumQty != null ? cumQty : BigDecimal.ZERO;
    }

    private List<CommandLogEntry> logOf(String orderId, String commandId) {
        return commandLogRepository.findByOrderIdOrderByReceivedAtAscIdAsc(orderId).stream()
                .filter(entry -> commandId.equals(entry.getCommandId()))
                .toList();
    }

    private double consumed(String type, String outcome) {
        var counter = meterRegistry.find("oms.commands.consumed").tag("type", type).tag("outcome", outcome).counter();
        return counter == null ? 0.0 : counter.count();
    }

    private double deadLettered(String exception) {
        var counter = meterRegistry.find(DeadLetterMetrics.DEAD_LETTERS)
                .tags("service", "oms-core", "topic", commandTopic, "side", "consumer", "exception", exception).counter();
        return counter == null ? 0 : counter.count();
    }

    private static String header(ConsumerRecord<?, ?> record, String key) {
        return new String(record.headers().lastHeader(key).value(), StandardCharsets.UTF_8);
    }

    /**
     * The key's records on the dead-letter topic, oldest first. Reads until {@code expected} have
     * arrived and then {@link TestWindows#SETTLE} more, to catch one too many; with {@code expected} 0
     * it reads to the topic's end and watches for {@code wait}.
     */
    private List<ConsumerRecord<String, byte[]>> deadLetters(String key, int expected, Duration wait) {
        Map<String, Object> config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "it-kept-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class);
        List<ConsumerRecord<String, byte[]>> found = new ArrayList<>();
        try (KafkaConsumer<String, byte[]> consumer = new KafkaConsumer<>(config)) {
            consumer.subscribe(List.of(dlt));
            if (expected == 0) {
                TestWindows.QuietWatch watch = new TestWindows.QuietWatch(consumer, wait);
                do {
                    for (var record : consumer.poll(Duration.ofMillis(250))) {
                        if (key.equals(record.key())) {
                            found.add(record);
                        }
                    }
                } while (watch.keepReading());
                return found;
            }
            long deadline = System.nanoTime() + wait.toNanos();
            while (System.nanoTime() < deadline && found.size() < expected) {
                for (var record : consumer.poll(Duration.ofMillis(250))) {
                    if (key.equals(record.key())) {
                        found.add(record);
                    }
                }
            }
            long settled = System.nanoTime() + TestWindows.SETTLE.toNanos();
            while (found.size() >= expected && System.nanoTime() < settled) {
                for (var record : consumer.poll(Duration.ofMillis(100))) {
                    if (key.equals(record.key())) {
                        found.add(record);
                    }
                }
            }
        }
        found.sort(java.util.Comparator.comparingLong(ConsumerRecord::timestamp));
        return found;
    }

    private static ConsumerRecord<byte[], byte[]> readAt(String topic, int partition, long offset) {
        Map<String, Object> config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false,
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class);
        try (KafkaConsumer<byte[], byte[]> consumer = new KafkaConsumer<>(config)) {
            TopicPartition tp = new TopicPartition(topic, partition);
            consumer.assign(List.of(tp));
            consumer.seek(tp, offset);
            long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            while (System.nanoTime() < deadline) {
                for (ConsumerRecord<byte[], byte[]> record : consumer.poll(Duration.ofMillis(200))) {
                    if (record.offset() == offset) {
                        return record;
                    }
                }
            }
        }
        throw new AssertionError("No record at " + topic + "/" + partition + "/" + offset);
    }
}
