package org.example.oms.health;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * Replication lag of the read-only query service (SPEC-0021), in {@code /actuator/health} and, with
 * details, in the group {@code /actuator/health/replica}.
 *
 * <p>The lag is the age of the newest replication heartbeat on this instance's database, the replica:
 * the primary writes {@code replication_heartbeat.beat_at} every second (ReplicationHeartbeat), and
 * logical replication brings it here. Measured with the replica's clock against the primary's, so
 * clock skew between the two hosts adds to or subtracts from it; a negative lag counts as in bounds.
 *
 * <p>The heartbeat also stops when only the primary's oms-core application is down. So the
 * subscription ({@code oms.query.subscription}) is read too, from {@code pg_stat_subscription}:
 * <ul>
 *   <li>no such subscription: {@code DOWN} {@code no-subscription}, this database is not the replica;
 *   <li>no heartbeat yet: {@code DOWN} {@code no-heartbeat};
 *   <li>heartbeat within {@code oms.query.max-replication-lag}: {@code UP};
 *   <li>heartbeat older, but the apply worker runs, has applied all it received and heard from the
 *       primary within {@code oms.query.stream-silence-limit}: {@code UP} {@code primary-idle};
 *   <li>otherwise {@code DOWN} {@code lag-exceeded}: a disabled or failing subscription has no apply
 *       worker.
 * </ul>
 * A failed query is {@code DOWN} with the exception's class, and logged at WARN at most once a minute.
 */
@Component("replication")
@Profile("query")
@Slf4j
public class ReplicationHealthIndicator implements HealthIndicator {

    static final String LAG_QUERY = "select (extract(epoch from clock_timestamp() - beat_at) * 1000)::bigint as lag_millis, "
            + "beat_at from replication_heartbeat where id = 1";
    /**
     * This subscription's apply worker (not table-sync or parallel apply workers): whether it runs, has
     * applied everything it received, and how long since it last heard from the primary. A subscription
     * without a running worker still has a row, with nulls. Readable without superuser.
     */
    static final String SUBSCRIPTION_QUERY = "select pid, received_lsn = latest_end_lsn as caught_up, "
            + "(extract(epoch from clock_timestamp() - last_msg_receipt_time) * 1000)::bigint as silence_millis "
            + "from pg_stat_subscription where subname = ? and relid is null and leader_pid is null";
    private static final Duration WARN_INTERVAL = Duration.ofMinutes(1);

    private final JdbcTemplate jdbc;
    private final Duration maxLag;
    private final String subscription;
    private final Duration streamSilenceLimit;
    private Instant lastWarning = Instant.MIN;

    @Autowired
    public ReplicationHealthIndicator(
            JdbcTemplate jdbc,
            @Value("${oms.query.max-replication-lag:PT30S}") Duration maxLag,
            @Value("${oms.query.subscription:oms_history}") String subscription,
            @Value("${oms.query.stream-silence-limit:PT2M}") Duration streamSilenceLimit) {
        this.jdbc = jdbc;
        this.maxLag = maxLag;
        this.subscription = subscription;
        this.streamSilenceLimit = streamSilenceLimit;
    }

    @Override
    public Health health() {
        try {
            List<Map<String, Object>> subscriptions = jdbc.queryForList(SUBSCRIPTION_QUERY, subscription);
            List<Map<String, Object>> beats = jdbc.queryForList(LAG_QUERY);
            Map<String, Object> worker = subscriptions.isEmpty() ? Map.of() : subscriptions.get(0);
            boolean active = worker.get("pid") != null;
            Health.Builder health;
            if (subscriptions.isEmpty()) {
                health = Health.down().withDetail("reason", "no-subscription");
            } else if (beats.isEmpty()) {
                health = Health.down().withDetail("reason", "no-heartbeat");
            } else {
                long lagMillis = ((Number) beats.get(0).get("lag_millis")).longValue();
                if (lagMillis <= maxLag.toMillis()) {
                    health = Health.up();
                } else if (active && streamingAndCaughtUp(worker)) {
                    health = Health.up().withDetail("reason", "primary-idle");
                } else {
                    health = Health.down().withDetail("reason", "lag-exceeded");
                }
                health.withDetail("lagMillis", lagMillis)
                        .withDetail("heartbeat", ((Timestamp) beats.get(0).get("beat_at")).toInstant().toString());
            }
            return health.withDetail("maxLagMillis", maxLag.toMillis())
                    .withDetail("subscription", subscription)
                    .withDetail("subscriptionActive", active)
                    .build();
        } catch (RuntimeException e) {
            warnAtMostOncePerMinute(e);
            return Health.down()
                    .withDetail("reason", e.getClass().getSimpleName())
                    .withDetail("maxLagMillis", maxLag.toMillis())
                    .withDetail("subscription", subscription)
                    .build();
        }
    }

    /** Applied all it received, and heard from the primary (data or keepalive) recently. */
    private boolean streamingAndCaughtUp(Map<String, Object> worker) {
        Object silence = worker.get("silence_millis");
        return Boolean.TRUE.equals(worker.get("caught_up"))
                && silence != null
                && ((Number) silence).longValue() <= streamSilenceLimit.toMillis();
    }

    private synchronized void warnAtMostOncePerMinute(RuntimeException e) {
        Instant now = Instant.now();
        if (Duration.between(lastWarning, now).compareTo(WARN_INTERVAL) >= 0) {
            lastWarning = now;
            log.warn("[query] replication health not readable, reporting DOWN: {}", e.toString());
        }
    }

    /** The heartbeat's age in milliseconds; empty without a heartbeat. For the lag gauge. */
    OptionalLong lagMillis() {
        List<Map<String, Object>> rows = jdbc.queryForList(LAG_QUERY);
        return rows.isEmpty()
                ? OptionalLong.empty()
                : OptionalLong.of(((Number) rows.get(0).get("lag_millis")).longValue());
    }
}
