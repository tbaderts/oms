package org.example.oms.service;

import java.util.concurrent.CompletableFuture;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.example.oms.kafka.CommandRedriveSender;
import org.example.oms.kafka.errors.DeadLetterSender;
import org.example.oms.mapper.AvroPayloadCodec;
import org.example.oms.mapper.ExecutionMessageMapper;
import org.example.oms.mapper.OrderExecutionMessageMapper;
import org.example.oms.mapper.OrderMessageMapper;
import org.example.oms.mapper.OutboxRecordMapper;
import org.example.oms.model.OutboxMessage;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.stereotype.Component;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.tracing.CurrentTraceContext;
import io.micrometer.tracing.Tracer;
import lombok.extern.slf4j.Slf4j;

/**
 * Converts a staged outbox message to its Avro form and sends it to Kafka.
 *
 * <p>Deliberately has no transaction and no error handling of its own: it either hands the record to
 * the producer or fails, and {@link OutboxRelay} decides what a failure means. Keeping the decision in one place is
 * what stops a failed send from being quietly swallowed.
 */
@Component
@Slf4j
public class MessagePublisher implements DeadLetterSender, CommandRedriveSender {

    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final KafkaTemplate<String, byte[]> deadLetterTemplate;
    private final OrderMessageMapper orderMessageMapper;
    private final ExecutionMessageMapper executionMessageMapper;
    private final OrderExecutionMessageMapper orderExecutionMessageMapper;
    private final AvroPayloadCodec payloadCodec;
    private final OutboxRecordMapper records;
    private final ObservationRegistry observationRegistry;
    private final OutboxTraceContext traces;

    /** Observation, timer and span-name prefix of one outbox row's send (SPEC-0082). */
    public static final String PUBLISH_OBSERVATION = "oms.outbox.publish";

    /** Without observations, for tests that build the publisher by hand. */
    public MessagePublisher(
            KafkaTemplate<String, Object> kafkaTemplate,
            KafkaTemplate<String, byte[]> deadLetterTemplate,
            OrderMessageMapper orderMessageMapper,
            ExecutionMessageMapper executionMessageMapper,
            OrderExecutionMessageMapper orderExecutionMessageMapper,
            AvroPayloadCodec payloadCodec) {
        this(kafkaTemplate, deadLetterTemplate, orderMessageMapper, executionMessageMapper,
                orderExecutionMessageMapper, payloadCodec, ObservationRegistry.NOOP,
                new OutboxTraceContext(Tracer.NOOP));
    }

    @Autowired
    public MessagePublisher(
            KafkaTemplate<String, Object> kafkaTemplate,
            @Qualifier("deadLetterTemplate") KafkaTemplate<String, byte[]> deadLetterTemplate,
            OrderMessageMapper orderMessageMapper,
            ExecutionMessageMapper executionMessageMapper,
            OrderExecutionMessageMapper orderExecutionMessageMapper,
            AvroPayloadCodec payloadCodec,
            ObservationRegistry observationRegistry,
            OutboxTraceContext traces) {
        this.traces = traces;
        this.observationRegistry = observationRegistry;
        this.kafkaTemplate = kafkaTemplate;
        this.deadLetterTemplate = deadLetterTemplate;
        this.orderMessageMapper = orderMessageMapper;
        this.executionMessageMapper = executionMessageMapper;
        this.orderExecutionMessageMapper = orderExecutionMessageMapper;
        this.payloadCodec = payloadCodec;
        this.records = new OutboxRecordMapper(
                orderMessageMapper, executionMessageMapper, orderExecutionMessageMapper, payloadCodec);
    }

    /**
     * Sends one staged message without waiting for the broker (SPEC-0026): the returned future
     * completes with the acknowledgement, or exceptionally if the broker rejected the record. The
     * relay awaits it, so the sends of different aggregates are in flight together.
     *
     * <p>The record key is the message's aggregate id, the order's root order id (its own id when it
     * has no root), so every record of one order tree goes to the same partition of each topic.
     *
     * @throws IllegalStateException if the row has no payload for its type; mapping and
     *     serialization failures are thrown here too, before anything is sent
     */
    public CompletableFuture<SendResult<String, Object>> publishAsync(OutboxMessage message) {
        return publishAsync(message, toRecord(message));
    }

    /**
     * Sends a row's record, already built, without waiting for the broker. The relay builds records
     * through {@link OutboxPayloads} before sending (SPEC-0047), since a pointer row's record is read
     * from the database.
     *
     * <p>Each send is an {@value #PUBLISH_OBSERVATION} observation (SPEC-0082): a span named {@code
     * outbox publish <topic>} with the template's producer span inside it, carrying the row's order,
     * correlation and aggregate ids, and a timer tagged with the topic and aggregate type. It ends
     * when the broker answers; a rejected send is recorded as its error. The span is a child of the
     * command's span that staged the row, so every send of a row, a retry or a redrive too, is in the
     * command's trace (SPEC-0148).
     */
    public CompletableFuture<SendResult<String, Object>> publishAsync(OutboxMessage message, Object record) {
        Observation observation = Observation.createNotStarted(PUBLISH_OBSERVATION, observationRegistry)
                .contextualName("outbox publish " + message.getTopic())
                .lowCardinalityKeyValue("topic", message.getTopic())
                .lowCardinalityKeyValue("oms.aggregate_type", String.valueOf(message.getAggregateType()));
        putIfPresent(observation, "oms.order_id", message.getOrderId());
        putIfPresent(observation, "oms.correlation_id", message.getCorrelationId());
        putIfPresent(observation, "oms.aggregate_id", message.getAggregateId());
        // Only while it starts, which is when the span takes its parent.
        try (CurrentTraceContext.Scope command = traces.open(message)) {
            observation.start();
        }

        CompletableFuture<SendResult<String, Object>> sent;
        try (Observation.Scope scope = observation.openScope()) {
            sent = kafkaTemplate.send(message.getTopic(), message.getAggregateId(), record);
        } catch (RuntimeException e) {
            observation.error(e);
            observation.stop();
            throw e;
        }
        return sent
                .whenComplete((result, failure) -> {
                    if (failure != null) {
                        observation.error(failure);
                    }
                    observation.stop();
                    if (failure == null) {
                        RecordMetadata metadata = result.getRecordMetadata();
                        log.debug(
                                "Published {} {} to {}-{} at offset {}",
                                message.getAggregateType(),
                                message.getAggregateId(),
                                metadata.topic(),
                                metadata.partition(),
                                metadata.offset());
                    }
                });
    }

    private static void putIfPresent(Observation observation, String key, String value) {
        if (value != null) {
            observation.highCardinalityKeyValue(key, value);
        }
    }

    /**
     * Builds the record of a row that carries its payload: PROJECTION rows, and ORDER and EXECUTION
     * rows staged before SPEC-0047.
     */
    public Object toRecord(OutboxMessage message) {
        return records.toRecord(message);
    }

    /** A dead letter of the outbox (Avro bytes or a JSON document), sent with the dead-letter producer (SPEC-0077). */
    @Override
    public CompletableFuture<?> sendBytes(ProducerRecord<String, byte[]> record) {
        return deadLetterTemplate.send(record);
    }

    /**
     * A redriven command, sent with the dead-letter producer (String key, raw bytes) to its original
     * topic (SPEC-0099, the approved P-06 exception); completes with where it was written.
     */
    @Override
    public CompletableFuture<RecordMetadata> send(ProducerRecord<String, byte[]> record) {
        return deadLetterTemplate.send(record).thenApply(SendResult::getRecordMetadata);
    }
}
