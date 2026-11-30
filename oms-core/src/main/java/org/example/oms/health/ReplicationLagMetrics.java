package org.example.oms.health;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * {@code oms.query.replication.lag}: the query service's replication lag in milliseconds (SPEC-0021),
 * read from the replica when scraped, the same figure health reports. NaN without a heartbeat or
 * when the replica cannot be read; health says why.
 */
@Component
@Profile("query")
@RequiredArgsConstructor
@Slf4j
public class ReplicationLagMetrics implements MeterBinder {

    private final ReplicationHealthIndicator replication;

    @Override
    public void bindTo(MeterRegistry registry) {
        Gauge.builder("oms.query.replication.lag", this, ReplicationLagMetrics::read)
                .description("Age of the newest replication heartbeat on the replica, in milliseconds")
                .baseUnit("milliseconds")
                .register(registry);
    }

    private double read() {
        try {
            return replication.lagMillis().stream().mapToDouble(lag -> lag).findFirst().orElse(Double.NaN);
        } catch (RuntimeException e) {
            log.debug("[query] replication lag not readable: {}", e.toString());
            return Double.NaN;
        }
    }
}
