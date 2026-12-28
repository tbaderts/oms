package org.example.streaming.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.apache.kafka.clients.consumer.ConsumerConfig;

import org.example.streaming.kafka.LivePositions;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import io.micrometer.observation.ObservationRegistry;

/**
 * Both receivers observe each record, so a consumer span continues the trace of the oms-core
 * producer that sent it (SPEC-0033 AC-3).
 */
class KafkaConfigTest {

    private final LivePositions positions = new LivePositions("oms_orders", "oms_executions");

    @Test
    void receiversObserveRecords() {
        KafkaConfig config = new KafkaConfig();
        ReflectionTestUtils.setField(config, "bootstrapServers", "localhost:9092");
        ReflectionTestUtils.setField(config, "schemaRegistryUrl", "mock://streaming-it");
        ObservationRegistry registry = ObservationRegistry.create();

        assertSame(registry, config.receiverOptions("oms_orders", registry, positions).observationRegistry());
        assertSame(registry, config.executionReceiverOptions(registry, positions).observationRegistry());
    }

    /** SPEC-0077: values are read as bytes and decoded per record, so a bad record cannot stop the stream. */
    @Test
    void receiversReadBytes() {
        KafkaConfig config = new KafkaConfig();
        ReflectionTestUtils.setField(config, "bootstrapServers", "localhost:9092");
        ReflectionTestUtils.setField(config, "schemaRegistryUrl", "mock://streaming-it");

        var options = config.receiverOptions("oms_orders", ObservationRegistry.create(), positions);

        assertEquals(org.apache.kafka.common.serialization.ByteArrayDeserializer.class,
                options.consumerProperty(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG));
    }

    /**
     * SPEC-0071 AC-3: live fills come from oms_executions, not oms_order_executions, and a first start
     * reads new fills only: history comes from the database snapshot.
     */
    @Test
    void executionReceiverReadsOmsExecutionsFromLatest() {
        KafkaConfig config = new KafkaConfig();
        ReflectionTestUtils.setField(config, "bootstrapServers", "localhost:9092");
        ReflectionTestUtils.setField(config, "schemaRegistryUrl", "mock://streaming-it");
        ReflectionTestUtils.setField(config, "executionsTopic", "oms_executions");

        var options = config.executionReceiverOptions(ObservationRegistry.create(), positions);

        assertEquals(List.of("oms_executions"), List.copyOf(options.subscriptionTopics()));
        assertEquals("latest", options.consumerProperty(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG));
    }

    /**
     * SPEC-0092 AC-8: a consumer group without a committed offset starts at {@code latest} on both
     * topics. History comes from the snapshot; re-reading oms_orders would only resend old orders.
     */
    @Test
    void bothReceiversStartAtLatest() {
        KafkaConfig config = new KafkaConfig();
        ReflectionTestUtils.setField(config, "bootstrapServers", "localhost:9092");
        ReflectionTestUtils.setField(config, "schemaRegistryUrl", "mock://streaming-it");
        ReflectionTestUtils.setField(config, "executionsTopic", "oms_executions");

        assertEquals("latest", config.receiverOptions("oms_orders", ObservationRegistry.create(), positions)
                .consumerProperty(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG));
        assertEquals("latest", config.executionReceiverOptions(ObservationRegistry.create(), positions)
                .consumerProperty(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG));
    }

    /** SPEC-0176: each start reads every partition of both topics, so it shares its group with no other. */
    @Test
    void eachStartHasAGroupOfItsOwn() {
        KafkaConfig config = new KafkaConfig();
        ReflectionTestUtils.setField(config, "bootstrapServers", "localhost:9092");
        ReflectionTestUtils.setField(config, "schemaRegistryUrl", "mock://streaming-it");
        ReflectionTestUtils.setField(config, "executionsTopic", "oms_executions");

        // the alert and the panels know the groups by this pattern
        assertTrue(config.groupId().matches("streaming-service-[0-9a-f]{8}"), config.groupId());
        assertNotEquals(config.groupId(), new KafkaConfig().groupId());
        assertEquals(config.groupId(), config.receiverOptions("oms_orders", ObservationRegistry.create(), positions)
                .consumerProperty(ConsumerConfig.GROUP_ID_CONFIG));
        assertEquals(config.groupId(), config.executionReceiverOptions(ObservationRegistry.create(), positions)
                .consumerProperty(ConsumerConfig.GROUP_ID_CONFIG));
    }
}
