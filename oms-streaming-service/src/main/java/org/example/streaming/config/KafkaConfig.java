package org.example.streaming.config;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.example.streaming.kafka.AvroRecordDecoder;
import org.example.streaming.kafka.LivePositions;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.micrometer.observation.ObservationRegistry;
import lombok.extern.slf4j.Slf4j;
import reactor.kafka.receiver.KafkaReceiver;
import reactor.kafka.receiver.ReceiverOptions;

/**
 * Reactive Kafka configuration for consuming order and execution events.
 * 
 * <p>Uses reactor-kafka for non-blocking event consumption that integrates
 * seamlessly with Spring WebFlux and RSocket streaming.
 * 
 * <p>Consumes Avro-serialized messages from OMS using Confluent Schema Registry.
 */
/**
 * The two receivers (orders, executions). Values are read as bytes and decoded per record by
 * {@link AvroRecordDecoder} (SPEC-0077), so a record that cannot be decoded is dead-lettered with the
 * bytes it arrived with instead of stopping the stream.
 */
@Configuration
@Slf4j
public class KafkaConfig {

    @Value("${spring.kafka.bootstrap-servers}")
    private String bootstrapServers;

    /**
     * New at each start (SPEC-0176): Kafka shares the partitions of a topic out among the members of a group, and
     * every instance needs all of them. The lag alert and the panels know these groups by the prefix.
     */
    private final String groupId = "streaming-service-" + UUID.randomUUID().toString().substring(0, 8);

    @Value("${spring.kafka.properties.schema.registry.url}")
    private String schemaRegistryUrl;

    @Value("${streaming.kafka.topics.orders}")
    private String ordersTopic;

    @Value("${streaming.kafka.topics.executions}")
    private String executionsTopic;

    /** The consumer group of both receivers. */
    public String groupId() {
        return groupId;
    }

    /**
     * Base consumer properties of both receivers. The group is new, so both start at {@code latest}
     * (SPEC-0092; fills since SPEC-0071): history comes from the database snapshot each subscription
     * takes, so replaying a topic would only resend past orders and fills as live events. Offsets are
     * committed for the lag on the broker only; {@link LivePositions} knows where to go on (SPEC-0176).
     */
    private Map<String, Object> consumerProperties() {
        Map<String, Object> props = new HashMap<>();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        props.put(ConsumerConfig.GROUP_ID_CONFIG, groupId);
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "latest");
        props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class);
        return props;
    }

    @Bean(destroyMethod = "close")
    public AvroRecordDecoder avroRecordDecoder() {
        return new AvroRecordDecoder(schemaRegistryUrl);
    }

    /**
     * Kafka receiver for order messages (Avro).
     * 
     * <p>Consumes OrderMessage Avro records from the orders topic.
     */
    @Bean
    public KafkaReceiver<String, byte[]> orderMessageReceiver(ObservationRegistry observationRegistry, LivePositions positions) {
        log.info("Reading {} and {} in the consumer group {}", ordersTopic, executionsTopic, groupId);
        return KafkaReceiver.create(receiverOptions(ordersTopic, observationRegistry, positions));
    }

    /**
     * Kafka receiver for fills (Avro), SPEC-0071: Execution records from {@code oms_executions}, the
     * fill as the venue reported it. The order as of the fill ({@code oms_order_executions}) is for
     * booking and downstream systems, not the blotter.
     */
    @Bean
    public KafkaReceiver<String, byte[]> executionReceiver(ObservationRegistry observationRegistry, LivePositions positions) {
        return KafkaReceiver.create(executionReceiverOptions(observationRegistry, positions));
    }

    /** Options for the fills topic ({@code oms_executions}). */
    ReceiverOptions<String, byte[]> executionReceiverOptions(ObservationRegistry observationRegistry, LivePositions positions) {
        return receiverOptions(executionsTopic, observationRegistry, positions);
    }

    /**
     * Options for one topic. Each received record is observed: its consumer span continues the trace
     * of the oms-core producer, from the record's {@code traceparent} header (SPEC-0033).
     */
    ReceiverOptions<String, byte[]> receiverOptions(String topic, ObservationRegistry observationRegistry, LivePositions positions) {
        return ReceiverOptions.<String, byte[]>create(consumerProperties())
                .subscription(java.util.Collections.singleton(topic))
                .addAssignListener(positions::assigned)
                .withObservation(observationRegistry);
    }
}
