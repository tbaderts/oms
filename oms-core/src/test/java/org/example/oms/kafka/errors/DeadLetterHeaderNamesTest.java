package org.example.oms.kafka.errors;

import static org.assertj.core.api.Assertions.assertThat;

import org.example.kafka.errors.DeadLetters;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.support.KafkaHeaders;

/**
 * SPEC-0107 AC-5: the library spells out Spring Kafka's dead-letter header names (it has no Spring
 * Kafka). They must be exactly Spring's {@code KafkaHeaders.DLT_*}, which {@code admin/DeadLetterReader}
 * reads and Spring's recoverer writes on the consumer side.
 */
class DeadLetterHeaderNamesTest {

    @Test
    void libraryHeaderNamesAreSpringKafkas() {
        assertThat(DeadLetters.DltHeaders.DLT_EXCEPTION_FQCN).isEqualTo(KafkaHeaders.DLT_EXCEPTION_FQCN);
        assertThat(DeadLetters.DltHeaders.DLT_EXCEPTION_CAUSE_FQCN).isEqualTo(KafkaHeaders.DLT_EXCEPTION_CAUSE_FQCN);
        assertThat(DeadLetters.DltHeaders.DLT_EXCEPTION_MESSAGE).isEqualTo(KafkaHeaders.DLT_EXCEPTION_MESSAGE);
        assertThat(DeadLetters.DltHeaders.DLT_EXCEPTION_STACKTRACE).isEqualTo(KafkaHeaders.DLT_EXCEPTION_STACKTRACE);
        assertThat(DeadLetters.DltHeaders.DLT_ORIGINAL_TOPIC).isEqualTo(KafkaHeaders.DLT_ORIGINAL_TOPIC);
        assertThat(DeadLetters.DltHeaders.DLT_ORIGINAL_PARTITION).isEqualTo(KafkaHeaders.DLT_ORIGINAL_PARTITION);
        assertThat(DeadLetters.DltHeaders.DLT_ORIGINAL_OFFSET).isEqualTo(KafkaHeaders.DLT_ORIGINAL_OFFSET);
        assertThat(DeadLetters.DltHeaders.DLT_ORIGINAL_TIMESTAMP).isEqualTo(KafkaHeaders.DLT_ORIGINAL_TIMESTAMP);
    }
}
