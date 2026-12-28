package org.example.streaming.kafka;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

/**
 * {@code kafkaReading}: down until this instance reads both live topics, and part of its readiness (SPEC-0176). A
 * Kafka that is lost later does not lead back: no event is lost by it, and all instances lose it at the same time.
 */
@Component
public class KafkaReadingHealthIndicator implements HealthIndicator {

    private final LivePositions positions;
    private final boolean kafkaEnabled;

    public KafkaReadingHealthIndicator(LivePositions positions,
            @Value("${streaming.kafka.enabled:true}") boolean kafkaEnabled) {
        this.positions = positions;
        this.kafkaEnabled = kafkaEnabled;
    }

    @Override
    public Health health() {
        if (!kafkaEnabled) {
            return Health.up().withDetail("reason", "Kafka is switched off").build();
        }
        return positions.isReading() ? Health.up().build()
                : Health.down().withDetail("reason", "The live topics are not read yet").build();
    }
}
