package org.omslab.core.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.omslab.common.model.msg.OrderAcceptCmd;
import org.omslab.core.testsupport.StubSchemaRegistry;
import org.omslab.kafka.errors.ErrorClassifier;

import io.confluent.kafka.serializers.KafkaAvroSerializer;
import io.confluent.kafka.serializers.subject.TopicRecordNameStrategy;

/**
 * SPEC-0204 AC-7 and AC-9: what the real deserializer throws for an unreachable registry and for a damaged
 * record, and how the error policy classifies it after {@link CommandDecoder}.
 */
class CommandDecoderTest {

    private static final String TOPIC = "commands";
    private static final String SCOPE = "command-decoder-test";
    /** The magic byte and the schema id in front of every Avro body. */
    private static final int PREFIX = 5;

    private final StubSchemaRegistry registry = new StubSchemaRegistry(SCOPE);
    private final OrderAcceptCmd command = new OrderAcceptCmd(CommandListenerTest.header("C-1"), "ORD-1");
    private CommandDecoder decoder;
    private byte[] record;

    @BeforeEach
    void setUp() {
        decoder = new CommandDecoder(registry.consumerProperties());
        try (KafkaAvroSerializer serializer = new KafkaAvroSerializer()) {
            serializer.configure(Map.of(
                    "schema.registry.url", "mock://" + SCOPE,
                    "auto.register.schemas", true,
                    "value.subject.name.strategy", TopicRecordNameStrategy.class.getName()), false);
            record = serializer.serialize(TOPIC, command);
        }
    }

    @AfterEach
    void tearDown() {
        decoder.close();
        registry.close();
    }

    @Test
    void refusedConnectionIsRetryable() {
        registry.refuseConnections();

        assertRetryableUntilTheRegistryIsBack();
    }

    @Test
    void unavailableRegistryIsRetryable() {
        registry.unavailable();

        assertRetryableUntilTheRegistryIsBack();
    }

    private void assertRetryableUntilTheRegistryIsBack() {
        Throwable failure = catchThrowable(() -> decoder.decode(TOPIC, record));
        assertThat(failure).isNotNull();
        assertThat(ErrorClassifier.isRetryable(failure)).as("retryable: %s", failure).isTrue();

        registry.up();
        assertThat(decoder.decode(TOPIC, record)).isEqualTo(command);
    }

    @Test
    void badRecordsAreUndecodable() {
        assertUndecodable("not Avro", new byte[] {1, 2, 3, 4, 5});
        assertUndecodable("unknown schema id", ByteBuffer.allocate(record.length).put(record).putInt(1, 999_999).array());
        assertUndecodable("cut-off body", Arrays.copyOf(record, record.length - 3));
        // The body starts with the length of the commandId: a varint whose every byte says that another follows.
        byte[] malformedNumber = record.clone();
        Arrays.fill(malformedNumber, PREFIX, record.length, (byte) 0xFF);
        assertUndecodable("malformed number", malformedNumber);
    }

    private void assertUndecodable(String what, byte[] value) {
        assertThatThrownBy(() -> decoder.decode(TOPIC, value)).as(what).isInstanceOf(UndecodableCommandException.class)
                .satisfies(failure -> assertThat(ErrorClassifier.isRetryable(failure)).as(what + " is retryable").isFalse());
    }
}
