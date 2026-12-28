package org.example.streaming.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;

/** SPEC-0176 AC-4 */
class KafkaReadingHealthIndicatorTest {

    private final LivePositions positions = mock(LivePositions.class);

    @Test
    void downUntilTheTopicsAreRead() {
        KafkaReadingHealthIndicator indicator = new KafkaReadingHealthIndicator(positions, true);

        Health starting = indicator.health();
        assertThat(starting.getStatus()).isEqualTo(Status.DOWN);
        assertThat(starting.getDetails()).containsEntry("reason", "The live topics are not read yet");

        when(positions.isReading()).thenReturn(true);
        assertThat(indicator.health().getStatus()).isEqualTo(Status.UP);
    }

    @Test
    void upWithoutKafka() {
        assertThat(new KafkaReadingHealthIndicator(positions, false).health().getStatus()).isEqualTo(Status.UP);
    }
}
