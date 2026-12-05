package org.example.common.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import tools.jackson.databind.json.JsonMapper;

/** SPEC-0109 AC-7: JsonHelper on Jackson 3, with the same output as the application's mapper. */
class JsonHelperTest {

    record Leg(String symbol, BigDecimal qty) {
    }

    record Sample(String id, Leg leg, Instant at) {
    }

    /** A value whose getter throws, so it cannot be serialized. */
    static class Unserializable {
        public String getValue() {
            throw new IllegalStateException("not serializable");
        }
    }

    @Test
    void serializesNestedObjectAndInstantLikeTheApplicationMapper() {
        Sample sample = new Sample("o-1", new Leg("AAPL", new BigDecimal("100.5")),
                Instant.parse("2026-12-05T10:15:30.123Z"));

        AtomicReference<String> expected = new AtomicReference<>();
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class))
                .run(context -> expected.set(context.getBean(JsonMapper.class).writeValueAsString(sample)));

        assertEquals(expected.get(), JsonHelper.toJson(sample));
    }

    @Test
    void throwsUncheckedForUnserializableValue() {
        assertThrows(RuntimeException.class, () -> JsonHelper.toJson(new Unserializable()));
    }
}
