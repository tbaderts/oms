package org.example.oms.service.command;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;

import org.apache.kafka.common.header.internals.RecordHeader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** SPEC-0149: a position in a header, which anyone who can write to the topic may have set. */
class RecordPositionTest {

    @Test
    void aPositionSurvivesItsHeader() {
        RecordPosition position = new RecordPosition("commands", 3, 5_000_000_000L);

        assertThat(position).hasToString("commands/3/5000000000");
        assertThat(RecordPosition.of(new RecordHeader("h", position.toHeader()))).isEqualTo(position);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "commands", "commands/1", "/1/2", "commands/x/2", "commands/1/", "commands/1/2/3"})
    void anythingElseIsNoPosition(String value) {
        assertThat(RecordPosition.of(new RecordHeader("h", value.getBytes(StandardCharsets.UTF_8)))).isNull();
        assertThat(RecordPosition.of(null)).isNull();
        assertThat(RecordPosition.of(new RecordHeader("h", null))).isNull();
    }
}
