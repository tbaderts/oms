package org.example.oms.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.example.common.model.msg.ExecutionCreateCmd;
import org.example.kafka.errors.DeadLetters;
import org.example.oms.model.CommandLogEntry;
import org.example.oms.model.CommandOutcome;
import org.example.oms.model.CommandSource;
import org.example.oms.repository.CommandLogRepository;
import org.example.oms.repository.OrderEventRepository;
import org.example.oms.security.OmsRole;
import org.example.oms.testsupport.TestJwtIssuer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.jayway.jsonpath.JsonPath;

import io.confluent.kafka.serializers.KafkaAvroSerializer;
import io.confluent.kafka.serializers.subject.TopicRecordNameStrategy;

/**
 * SPEC-0099 AC-4, AC-5, AC-6: an operator redrives a dead-lettered fill from
 * {@code commands.oms-core.DLT} over the command API (ops token, real filter chain). The dead letter is
 * written as Spring's recoverer writes one: the original bytes, {@code kafka_dlt-*} headers and
 * {@code dlt-source} / {@code dlt-service}.
 */
class CommandRedriveIntegrationTest extends AbstractFillFlowIntegrationTest {

    private static final String OPS = TestJwtIssuer.shared().bearer("ops-1", OmsRole.OPS);
    private static final String REDRIVE = "/api/command/admin/dead-letters/{topic}/records/{partition}/{offset}/redrive";

    @Autowired OrderEventRepository orderEventRepository;
    @Autowired CommandLogRepository commandLogRepository;

    private MockMvc operator;
    private String dlt;

    @BeforeEach
    void securedOperator() {
        noAmbientCaller();
        operator = MockMvcBuilders.webAppContextSetup(webApplicationContext).apply(springSecurity()).build();
        dlt = commandTopic + ".oms-core.DLT";
    }

    /** AC-4 */
    @Test
    void redrivenFillIsAppliedOnce() throws Exception {
        String orderId = createLiveOrder();
        ExecutionCreateCmd command = fill(orderId + "-E1", orderId, "10");
        String commandId = command.getHeader().getCommandId();
        byte[] value = serialize(command);
        RecordMetadata deadLetter = writeDeadLetter(orderId, value, true);
        int events = events(orderId);

        MockHttpServletResponse answer = redrive(deadLetter.partition(), deadLetter.offset());

        assertThat(answer.getStatus()).as(answer.getContentAsString()).isEqualTo(200);
        String body = answer.getContentAsString();
        assertThat((String) JsonPath.read(body, "$.topic")).isEqualTo(commandTopic);
        assertThat((String) JsonPath.read(body, "$.deadLetterTopic")).isEqualTo(dlt);
        assertThat((Integer) JsonPath.read(body, "$.deadLetterPartition")).isEqualTo(deadLetter.partition());
        assertThat(((Number) JsonPath.read(body, "$.deadLetterOffset")).longValue()).isEqualTo(deadLetter.offset());
        assertThat((String) JsonPath.read(body, "$.key")).isEqualTo(orderId);
        int partition = JsonPath.read(body, "$.partition");
        long offset = ((Number) JsonPath.read(body, "$.offset")).longValue();

        ConsumerRecord<byte[], byte[]> written = readAt(commandTopic, partition, offset);
        assertThat(written.value()).as("the original bytes").isEqualTo(value);
        assertThat(new String(written.key(), StandardCharsets.UTF_8)).isEqualTo(orderId);
        assertThat(new String(written.headers().lastHeader("oms-redrive-of").value(), StandardCharsets.UTF_8))
                .isEqualTo(dlt + "/" + deadLetter.partition() + "/" + deadLetter.offset());
        assertThat(written.headers().lastHeader(DeadLetters.DltHeaders.DLT_ORIGINAL_TOPIC)).as("DLT headers dropped").isNull();
        assertThat(written.headers().lastHeader(DeadLetters.HEADER_SOURCE)).isNull();

        awaitWithin(Duration.ofSeconds(10),
                () -> logOf(orderId, commandId).stream().anyMatch(e -> e.getOutcome() == CommandOutcome.APPLIED),
                "the redriven fill applied within 10 s (AC-4)");
        assertThat(events(orderId)).as("one new event").isEqualTo(events + 1);
        assertThat(executionCount(orderId)).isEqualTo(1);
    }

    /** SPEC-0146 AC-6, AC-7: the call itself is in the command log, whether it was carried out or refused. */
    @Test
    void aDeadLetterRedriveIsInTheCommandLog() throws Exception {
        String orderId = createLiveOrder();
        RecordMetadata deadLetter = writeDeadLetter(orderId, serialize(fill(orderId + "-E1", orderId, "10")), true);

        assertThat(redrive(deadLetter.partition(), deadLetter.offset()).getStatus()).isEqualTo(200);
        assertThat(redrive(0, 888_888_888L).getStatus()).isEqualTo(404);

        CommandLogEntry carriedOut = redriveOf(dlt + "/" + deadLetter.partition() + "/" + deadLetter.offset());
        assertThat(carriedOut.getType()).isEqualTo("CommandRedrive");
        assertThat(carriedOut.getPrincipal()).isEqualTo("ops-1");
        assertThat(carriedOut.getOutcome()).isEqualTo(CommandOutcome.APPLIED);
        assertThat(carriedOut.getReason()).startsWith("REDRIVEN ").contains("written to " + commandTopic + "/");
        assertThat(carriedOut.getOrderId()).as("the record is not decoded").isNull();
        CommandLogEntry refused = redriveOf(dlt + "/0/888888888");
        assertThat(refused.getOutcome()).isEqualTo(CommandOutcome.REFUSED);
        assertThat(refused.getReason()).startsWith("NOT_FOUND ");
        awaitUntil(() -> executionCount(orderId) == 1, "the redriven fill applied");
    }

    /** AC-5 */
    @Test
    void secondRedriveIsRefusedAsDuplicate() throws Exception {
        String orderId = createLiveOrder();
        ExecutionCreateCmd command = fill(orderId + "-E1", orderId, "10");
        String commandId = command.getHeader().getCommandId();
        RecordMetadata deadLetter = writeDeadLetter(orderId, serialize(command), true);
        assertThat(redrive(deadLetter.partition(), deadLetter.offset()).getStatus()).isEqualTo(200);
        awaitUntil(() -> logOf(orderId, commandId).stream().anyMatch(e -> e.getOutcome() == CommandOutcome.APPLIED),
                "the first redrive applied");
        int events = events(orderId);

        assertThat(redrive(deadLetter.partition(), deadLetter.offset()).getStatus()).isEqualTo(200);

        awaitUntil(() -> logOf(orderId, commandId).size() == 2, "the second delivery logged");
        Thread.sleep(TestWindows.QUIET.toMillis());
        assertThat(events(orderId)).as("no second fill").isEqualTo(events);
        assertThat(executionCount(orderId)).isEqualTo(1);
        List<CommandLogEntry> log = logOf(orderId, commandId);
        assertThat(log).hasSize(2);
        assertThat(log.getLast().getOutcome()).isEqualTo(CommandOutcome.REFUSED);
        assertThat(log.getLast().getReason()).as("refused as a duplicate").containsIgnoringCase("duplicate");
    }

    /** AC-6 */
    @Test
    void unknownOffsetIs404() throws Exception {
        writeDeadLetter("ORD-NONE-" + UUID.randomUUID(), new byte[] {1}, true); // the topic exists
        Map<TopicPartition, Long> before = endOffsets(commandTopic);

        MockHttpServletResponse answer = redrive(0, 999_999_999L);

        assertThat(answer.getStatus()).isEqualTo(404);
        assertThat((String) JsonPath.read(answer.getContentAsString(), "$.type")).isEqualTo("urn:oms:error:not-found");
        assertThat(endOffsets(commandTopic)).as("nothing written").isEqualTo(before);
    }

    /** AC-6 */
    @Test
    void recordWithoutHeaderIs422AndNothingWritten() throws Exception {
        String orderId = createLiveOrder();
        RecordMetadata deadLetter = writeDeadLetter(orderId, serialize(fill(orderId + "-E1", orderId, "10")), false);
        Map<TopicPartition, Long> before = endOffsets(commandTopic);

        MockHttpServletResponse answer = redrive(deadLetter.partition(), deadLetter.offset());

        assertThat(answer.getStatus()).isEqualTo(422);
        assertThat((String) JsonPath.read(answer.getContentAsString(), "$.type")).isEqualTo("urn:oms:error:not-redrivable");
        MockHttpServletResponse otherTopic = operator.perform(post(REDRIVE, "orders.oms-core.DLT", 0, 0)
                .header("Authorization", OPS)).andReturn().getResponse();
        assertThat(otherTopic.getStatus()).isEqualTo(422);
        assertThat(endOffsets(commandTopic)).as("nothing written").isEqualTo(before);
        assertThat(executionCount(orderId)).isZero();
    }

    // --- helpers -------------------------------------------------------------------------------

    private static void awaitWithin(Duration limit, java.util.function.BooleanSupplier condition, String description)
            throws InterruptedException {
        long deadline = System.nanoTime() + limit.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Timed out after " + limit + " waiting for: " + description);
    }

    private MockHttpServletResponse redrive(int partition, long offset) throws Exception {
        return operator.perform(post(REDRIVE, dlt, partition, offset).header("Authorization", OPS)).andReturn().getResponse();
    }

    /** The one REDRIVE row about this target. */
    private CommandLogEntry redriveOf(String target) {
        List<CommandLogEntry> rows = commandLogRepository.findAll().stream()
                .filter(entry -> entry.getSource() == CommandSource.REDRIVE
                        && target.equals(JsonPath.<String>read(entry.getPayload(), "$.target")))
                .toList();
        assertThat(rows).as("one row for " + target).hasSize(1);
        return rows.getFirst();
    }

    private int events(String orderId) {
        return orderEventRepository.findByOrderIdOrderByVersionAsc(orderId).size();
    }

    private List<CommandLogEntry> logOf(String orderId, String commandId) {
        return commandLogRepository.findByOrderIdOrderByReceivedAtAscIdAsc(orderId).stream()
                .filter(entry -> commandId.equals(entry.getCommandId()))
                .toList();
    }

    private byte[] serialize(ExecutionCreateCmd command) {
        Map<String, Object> config = new HashMap<>(producerFactory.getConfigurationProperties());
        config.put("auto.register.schemas", true);
        config.put("value.subject.name.strategy", TopicRecordNameStrategy.class.getName());
        try (KafkaAvroSerializer serializer = new KafkaAvroSerializer()) {
            serializer.configure(config, false);
            return serializer.serialize(commandTopic, command);
        }
    }

    /** A dead letter as Spring's recoverer writes it, optionally without {@code kafka_dlt-original-topic}. */
    private RecordMetadata writeDeadLetter(String key, byte[] value, boolean withOriginalTopic) throws Exception {
        ProducerRecord<String, byte[]> record = new ProducerRecord<>(dlt, 0, key, value);
        if (withOriginalTopic) {
            record.headers().add(DeadLetters.DltHeaders.DLT_ORIGINAL_TOPIC, commandTopic.getBytes(StandardCharsets.UTF_8));
        }
        record.headers().add(DeadLetters.DltHeaders.DLT_ORIGINAL_PARTITION, ByteBuffer.allocate(4).putInt(0).array());
        record.headers().add(DeadLetters.DltHeaders.DLT_ORIGINAL_OFFSET, ByteBuffer.allocate(8).putLong(42L).array());
        record.headers().add(DeadLetters.DltHeaders.DLT_EXCEPTION_FQCN,
                "org.apache.kafka.common.errors.TimeoutException".getBytes(StandardCharsets.UTF_8));
        record.headers().add(DeadLetters.HEADER_SOURCE, DeadLetters.CONSUMER.getBytes(StandardCharsets.UTF_8));
        record.headers().add(DeadLetters.HEADER_SERVICE, "oms-core".getBytes(StandardCharsets.UTF_8));
        Map<String, Object> config = Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class);
        try (var producer = new org.apache.kafka.clients.producer.KafkaProducer<String, byte[]>(config)) {
            return producer.send(record).get(10, TimeUnit.SECONDS);
        }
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

    private static Map<TopicPartition, Long> endOffsets(String topic) throws Exception {
        try (Admin admin = Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers()))) {
            var description = admin.describeTopics(List.of(topic)).allTopicNames().get(10, TimeUnit.SECONDS).get(topic);
            Map<TopicPartition, OffsetSpec> request = description.partitions().stream()
                    .collect(Collectors.toMap(p -> new TopicPartition(topic, p.partition()), p -> OffsetSpec.latest()));
            return admin.listOffsets(request).all().get(10, TimeUnit.SECONDS).entrySet().stream()
                    .collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue().offset()));
        }
    }
}
