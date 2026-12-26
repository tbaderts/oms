package org.example.oms.service.command;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import org.junit.jupiter.api.Test;

/** SPEC-0150: who sent a command is stored with its event and its log row, in columns of 255. */
class CommandOriginTest {

    @Test
    void anOverLongPrincipalIsCutToItsColumn() {
        Instant now = Instant.now();

        assertThat(CommandOrigin.kafka("p".repeat(300), now, null).principal()).isEqualTo("p".repeat(255));
        assertThat(CommandOrigin.rest("p".repeat(255), now).principal()).hasSize(255);
        assertThat(CommandOrigin.kafka(null, now, null).principal()).isNull();
    }
}
