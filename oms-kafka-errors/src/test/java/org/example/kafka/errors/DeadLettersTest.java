package org.example.kafka.errors;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;

import org.apache.kafka.common.header.Headers;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.support.KafkaHeaders;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/** SPEC-0077: dead-letter topic names, headers and the dead-letter counter. */
class DeadLettersTest {

    private final DeadLetters deadLetters = new DeadLetters("svc");

    private static String text(Headers headers, String key) {
        return new String(headers.lastHeader(key).value(), StandardCharsets.UTF_8);
    }

    @Test
    void topicIsSourceServiceAndSuffix() {
        assertThat(deadLetters.topicFor("commands")).isEqualTo("commands.svc.DLT");
        assertThat(deadLetters.topicFor("oms_orders")).endsWith(DeadLetters.SUFFIX);
    }

    @Test
    void producerFailureHeadersMatchSpringsNames() {
        Headers headers = new RecordHeaders();
        deadLetters.addFailure(headers, "oms_orders", new IllegalStateException("send failed", new NullPointerException("value")), DeadLetters.PRODUCER);

        assertThat(text(headers, KafkaHeaders.DLT_EXCEPTION_FQCN)).isEqualTo(IllegalStateException.class.getName());
        assertThat(text(headers, KafkaHeaders.DLT_EXCEPTION_MESSAGE)).isEqualTo("send failed");
        assertThat(text(headers, KafkaHeaders.DLT_EXCEPTION_CAUSE_FQCN)).isEqualTo(NullPointerException.class.getName());
        assertThat(text(headers, KafkaHeaders.DLT_ORIGINAL_TOPIC)).isEqualTo("oms_orders");
        assertThat(text(headers, DeadLetters.HEADER_SOURCE)).isEqualTo("producer");
        assertThat(text(headers, DeadLetters.HEADER_SERVICE)).isEqualTo("svc");
        assertThat(headers.lastHeader(KafkaHeaders.DLT_ORIGINAL_TIMESTAMP).value()).hasSize(8);
        assertThat(text(headers, KafkaHeaders.DLT_EXCEPTION_STACKTRACE).length()).isLessThanOrEqualTo(DeadLetters.MAX_STACKTRACE);
    }

    @Test
    void addSourceReplacesEarlierValues() {
        Headers headers = new RecordHeaders();
        deadLetters.addSource(headers, DeadLetters.PRODUCER);
        deadLetters.addSource(headers, DeadLetters.CONSUMER);
        assertThat(headers.headers(DeadLetters.HEADER_SOURCE)).hasSize(1);
        assertThat(text(headers, DeadLetters.HEADER_SOURCE)).isEqualTo("consumer");
    }

    @Test
    void countsByServiceTopicSideAndRootCause() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        DeadLetterMetrics metrics = new DeadLetterMetrics(registry, "svc");
        metrics.deadLettered("commands", DeadLetters.CONSUMER, new RuntimeException(new NullPointerException()));
        metrics.deadLettered("commands", DeadLetters.CONSUMER, new NullPointerException());
        metrics.deadLetterFailed("commands");

        assertThat(registry.get(DeadLetterMetrics.DEAD_LETTERS)
                .tags("service", "svc", "topic", "commands", "side", "consumer", "exception", "NullPointerException")
                .counter().count()).isEqualTo(2.0);
        assertThat(registry.get(DeadLetterMetrics.DEAD_LETTERS_FAILED).tags("topic", "commands").counter().count()).isEqualTo(1.0);
    }

    @Test
    void consumerFailureHeadersUseSpringsNamesAndTheRecordsOrigin() {
        Headers headers = new RecordHeaders();
        deadLetters.addConsumerFailure(headers, "oms_orders", 2, 41L, 1_764_061_200_000L, new NullPointerException("x"));

        assertThat(text(headers, KafkaHeaders.DLT_ORIGINAL_TOPIC)).isEqualTo("oms_orders");
        assertThat(java.nio.ByteBuffer.wrap(headers.lastHeader(KafkaHeaders.DLT_ORIGINAL_PARTITION).value()).getInt()).isEqualTo(2);
        assertThat(java.nio.ByteBuffer.wrap(headers.lastHeader(KafkaHeaders.DLT_ORIGINAL_OFFSET).value()).getLong()).isEqualTo(41L);
        assertThat(java.nio.ByteBuffer.wrap(headers.lastHeader(KafkaHeaders.DLT_ORIGINAL_TIMESTAMP).value()).getLong()).isEqualTo(1_764_061_200_000L);
        assertThat(headers.headers(KafkaHeaders.DLT_ORIGINAL_TIMESTAMP)).hasSize(1);
        assertThat(text(headers, KafkaHeaders.DLT_EXCEPTION_FQCN)).isEqualTo(NullPointerException.class.getName());
        assertThat(text(headers, DeadLetters.HEADER_SOURCE)).isEqualTo("consumer");
    }

    /** The library spells out Spring Kafka's header names (it has no Spring Kafka at runtime); they must be Spring's. */
    @Test
    void headerNamesAreSpringKafkas() {
        assertThat(DeadLetters.DltHeaders.DLT_EXCEPTION_FQCN).isEqualTo(KafkaHeaders.DLT_EXCEPTION_FQCN);
        assertThat(DeadLetters.DltHeaders.DLT_EXCEPTION_CAUSE_FQCN).isEqualTo(KafkaHeaders.DLT_EXCEPTION_CAUSE_FQCN);
        assertThat(DeadLetters.DltHeaders.DLT_EXCEPTION_MESSAGE).isEqualTo(KafkaHeaders.DLT_EXCEPTION_MESSAGE);
        assertThat(DeadLetters.DltHeaders.DLT_EXCEPTION_STACKTRACE).isEqualTo(KafkaHeaders.DLT_EXCEPTION_STACKTRACE);
        assertThat(DeadLetters.DltHeaders.DLT_ORIGINAL_TOPIC).isEqualTo(KafkaHeaders.DLT_ORIGINAL_TOPIC);
        assertThat(DeadLetters.DltHeaders.DLT_ORIGINAL_PARTITION).isEqualTo(KafkaHeaders.DLT_ORIGINAL_PARTITION);
        assertThat(DeadLetters.DltHeaders.DLT_ORIGINAL_OFFSET).isEqualTo(KafkaHeaders.DLT_ORIGINAL_OFFSET);
        assertThat(DeadLetters.DltHeaders.DLT_ORIGINAL_TIMESTAMP).isEqualTo(KafkaHeaders.DLT_ORIGINAL_TIMESTAMP);
    }

    /** The stack trace header names the failure, its frames and its causes. */
    @Test
    void stackTraceIncludesFramesAndCauses() {
        String trace = DeadLetters.stackTrace(new IllegalStateException("outer", new java.io.IOException("inner")));

        assertThat(trace).startsWith("java.lang.IllegalStateException: outer\n\tat ");
        assertThat(trace).contains("Caused by: java.io.IOException: inner\n");
        assertThat(trace).contains("DeadLettersTest.stackTraceIncludesFramesAndCauses");
    }
}
