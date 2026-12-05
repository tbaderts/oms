package org.example.oms.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.ProducerFactory;

/**
 * SPEC-0103 AC-9: a create beyond its account's limit that arrives on the commands topic is refused as
 * over HTTP: no order, the command log shows REFUSED with the limit reason, the record is acknowledged
 * (the group's offset moves past it) and nothing reaches the commands dead-letter topic.
 */
class PreTradeLimitKafkaIntegrationTest extends AbstractKafkaPostgresIntegrationTest {

    @Autowired ProducerFactory<Object, Object> producerFactory;
    @Autowired JdbcTemplate jdbc;
    @Value("${kafka.command-topic}") String commandTopic;
    @Value("${spring.kafka.consumer.group-id}") String groupId;
    @Value("${kafka.error-policy.retry-for}") Duration retryFor;

    @Test
    void limitBreachOnCommandsTopicIsRefusedAckedNotDeadLettered() throws Exception {
        String account = ReferenceDataFixtures.accountWithLimits(jdbc, "ACC-PTL-K-" + UUID.randomUUID(),
                new BigDecimal("1000"), new BigDecimal("100000"), new BigDecimal("150000"), "USD");
        String clOrdId = "CL-PTL-K-" + UUID.randomUUID();
        String commandId = "cmd-ptl-k-" + UUID.randomUUID();
        var command = new org.example.common.model.msg.OrderCreateCmd(
                TestCommands.header(commandId),
                org.example.common.model.msg.Order.newBuilder()
                        .setClOrdId(clOrdId)
                        .setSessionId("SES-PTL-K")
                        .setAccount(account)
                        .setSymbol("AAPL")
                        .setSide(org.example.common.model.msg.Side.BUY)
                        .setOrdType(org.example.common.model.msg.OrdType.LIMIT)
                        .setPrice(new BigDecimal("1.00000000"))
                        .setOrderQty(new BigDecimal("1001.00000000"))
                        .setTimeInForce(org.example.common.model.msg.TimeInForce.DAY)
                        .build());

        RecordMetadata sent = TestCommands.commandTemplate(producerFactory)
                .send(commandTopic, clOrdId, command).get(10, TimeUnit.SECONDS).getRecordMetadata();

        awaitUntil(() -> jdbc.queryForObject(
                "select count(*) from command_log where command_id = ? and outcome is not null", Integer.class, commandId) > 0,
                "the create consumed and its outcome logged");
        assertEquals(0, jdbc.queryForObject("select count(*) from orders where cl_ord_id = ?", Integer.class, clOrdId));
        Map<String, Object> logged = jdbc.queryForMap(
                "select outcome, reason from command_log where command_id = ? order by id desc limit 1", commandId);
        assertEquals("REFUSED", logged.get("outcome"));
        String reason = String.valueOf(logged.get("reason"));
        assertTrue(reason.contains("Account " + account + ": order quantity 1001 exceeds the maximum order quantity limit of 1000"),
                reason);

        TopicPartition partition = new TopicPartition(sent.topic(), sent.partition());
        awaitUntil(() -> committed(partition) > sent.offset(), "the offset committed past the record");

        assertEquals(List.of(), deadLetters(clOrdId, retryFor.plusSeconds(2)), "nothing dead-lettered");
    }

    /** The listener group's committed offset on {@code partition} (the next to read), -1 when none. */
    private long committed(TopicPartition partition) {
        try (Admin admin = Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers()))) {
            var offset = admin.listConsumerGroupOffsets(groupId).partitionsToOffsetAndMetadata()
                    .get(10, TimeUnit.SECONDS).get(partition);
            return offset == null ? -1 : offset.offset();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** The key's records on the commands dead-letter topic, read from the start for {@code wait}. */
    private List<String> deadLetters(String key, Duration wait) {
        Map<String, Object> config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "it-ptl-dlt-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class);
        List<String> found = new ArrayList<>();
        try (KafkaConsumer<String, byte[]> consumer = new KafkaConsumer<>(config)) {
            consumer.subscribe(List.of(commandTopic + ".oms-core.DLT"));
            long deadline = System.nanoTime() + wait.toNanos();
            while (System.nanoTime() < deadline) {
                for (ConsumerRecord<String, byte[]> record : consumer.poll(Duration.ofMillis(250))) {
                    if (key.equals(record.key())) {
                        found.add(record.topic() + "@" + record.offset());
                    }
                }
            }
        }
        return found;
    }

    private static void awaitUntil(java.util.function.BooleanSupplier condition, String description)
            throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(200);
        }
        throw new AssertionError("Timed out waiting for: " + description);
    }
}
