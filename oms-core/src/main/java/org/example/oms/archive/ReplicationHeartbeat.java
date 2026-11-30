package org.example.oms.archive;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.function.BooleanSupplier;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;

/**
 * Writes the replication heartbeat on the primary (SPEC-0021): one row in {@code replication_heartbeat},
 * set to the database's clock every second. Publication {@code oms_history} carries it to the replica,
 * where the query service reports {@code clock_timestamp() - beat_at} as replication lag.
 *
 * <p>Every primary instance with the replica on beats, without leadership: updating the same row from
 * several instances is harmless, and a long job on the scheduler leader cannot delay the beat and so
 * fake lag. A failure is counted in {@code oms.replica.heartbeat.failures} and logged at WARN at most
 * once a minute; the next beat tries again.
 */
@Component
@ConditionalOnProperty(name = "oms.replica.enabled", havingValue = "true")
@Slf4j
public class ReplicationHeartbeat {

    static final String UPSERT = "insert into replication_heartbeat (id, beat_at) values (1, clock_timestamp()) "
            + "on conflict (id) do update set beat_at = excluded.beat_at";
    private static final Duration WARN_INTERVAL = Duration.ofMinutes(1);

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final Counter failures;
    private Instant lastWarning = Instant.MIN;

    /** Whether the replica has every published table and its subscription covers them. */
    private final BooleanSupplier replicaReady;

    @Autowired
    public ReplicationHeartbeat(JdbcTemplate jdbc, MeterRegistry meters, ReplicaSchema replicaSchema) {
        this(jdbc, meters, Clock.systemUTC(), replicaSchema::ready);
    }

    ReplicationHeartbeat(JdbcTemplate jdbc, MeterRegistry meters, Clock clock, BooleanSupplier replicaReady) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.replicaReady = replicaReady;
        this.failures = Counter.builder("oms.replica.heartbeat.failures")
                .description("Replication heartbeats the primary failed to write")
                .register(meters);
    }

    /**
     * Upserts the heartbeat, but only once ReplicaSchema has migrated and subscribed the replica in this
     * run: a change to a published table the replica lacks would stall its apply worker for every
     * table. Until then the query service reports no fresh heartbeat, which is the truth.
     */
    @Scheduled(fixedDelayString = "${oms.replica.heartbeat-interval-ms:1000}")
    public void beat() {
        if (!replicaReady.getAsBoolean()) {
            return;
        }
        try {
            jdbc.update(UPSERT);
        } catch (RuntimeException e) {
            failures.increment();
            Instant now = clock.instant();
            if (Duration.between(lastWarning, now).compareTo(WARN_INTERVAL) >= 0) {
                lastWarning = now;
                log.warn("[replica] heartbeat not written, the query service's lag will grow: {}", e.toString());
            }
        }
    }
}
