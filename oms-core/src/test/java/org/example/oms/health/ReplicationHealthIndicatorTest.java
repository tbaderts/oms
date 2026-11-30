package org.example.oms.health;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/** SPEC-0021 AC-9: the query service's health from the replication heartbeat and its subscription. */
class ReplicationHealthIndicatorTest {

    private static final Duration MAX = Duration.ofSeconds(30);
    private static final Duration SILENCE = Duration.ofMinutes(2);
    private static final Instant BEAT = Instant.parse("2026-11-29T12:00:00Z");
    private static final String SUBSCRIPTION = "oms_history";

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final ReplicationHealthIndicator indicator = new ReplicationHealthIndicator(jdbc, MAX, SUBSCRIPTION, SILENCE);

    private void heartbeat(long lagMillis) {
        when(jdbc.queryForList(eq(ReplicationHealthIndicator.LAG_QUERY)))
                .thenReturn(List.of(Map.of("lag_millis", lagMillis, "beat_at", Timestamp.from(BEAT))));
    }

    /** This instance's subscription: its apply worker running or not, caught up or not, last heard from. */
    private void subscription(boolean workerRunning, boolean caughtUp, long silenceMillis) {
        Map<String, Object> row = new HashMap<>();
        row.put("pid", workerRunning ? 4711 : null);
        row.put("caught_up", workerRunning ? caughtUp : null);
        row.put("silence_millis", workerRunning ? silenceMillis : null);
        when(jdbc.queryForList(eq(ReplicationHealthIndicator.SUBSCRIPTION_QUERY), eq(SUBSCRIPTION))).thenReturn(List.of(row));
    }

    @Test
    void statusFromLag() {
        subscription(true, true, 1_000);
        heartbeat(30_000);
        Health atMax = indicator.health();
        assertEquals(Status.UP, atMax.getStatus());
        assertEquals(30_000L, atMax.getDetails().get("lagMillis"));
        assertEquals(30_000L, atMax.getDetails().get("maxLagMillis"));
        assertEquals(BEAT.toString(), atMax.getDetails().get("heartbeat"));
        assertEquals(true, atMax.getDetails().get("subscriptionActive"));

        subscription(true, false, 1_000); // streaming but behind
        heartbeat(30_001);
        Health behind = indicator.health();
        assertEquals(Status.DOWN, behind.getStatus());
        assertEquals("lag-exceeded", behind.getDetails().get("reason"));
        assertEquals(30_001L, behind.getDetails().get("lagMillis"));
    }

    /** Replication stopped (subscription disabled or failing): no apply worker, so a stale heartbeat is lag. */
    @Test
    void staleHeartbeatWithoutApplyWorkerIsDown() {
        subscription(false, false, 0);
        heartbeat(45_000);

        Health stopped = indicator.health();

        assertEquals(Status.DOWN, stopped.getStatus());
        assertEquals("lag-exceeded", stopped.getDetails().get("reason"));
        assertEquals(false, stopped.getDetails().get("subscriptionActive"));
    }

    /** The primary's oms-core is down, its database is not: in sync, the heartbeat merely stopped. */
    @Test
    void staleHeartbeatWhileStreamingAndCaughtUpIsPrimaryIdle() {
        subscription(true, true, 25_000);
        heartbeat(600_000);

        Health idle = indicator.health();

        assertEquals(Status.UP, idle.getStatus());
        assertEquals("primary-idle", idle.getDetails().get("reason"));
        assertEquals(600_000L, idle.getDetails().get("lagMillis"));
    }

    /** Nothing heard from the primary for longer than the silence limit: not known to be in sync. */
    @Test
    void staleHeartbeatAndSilentPrimaryIsDown() {
        subscription(true, true, 121_000);
        heartbeat(600_000);

        Health silent = indicator.health();

        assertEquals(Status.DOWN, silent.getStatus());
        assertEquals("lag-exceeded", silent.getDetails().get("reason"));
    }

    /** A query instance whose database is not the replica (no such subscription) is DOWN. */
    @Test
    void noSubscriptionIsDown() {
        when(jdbc.queryForList(eq(ReplicationHealthIndicator.SUBSCRIPTION_QUERY), eq(SUBSCRIPTION))).thenReturn(List.of());
        heartbeat(500);

        Health notReplica = indicator.health();

        assertEquals(Status.DOWN, notReplica.getStatus());
        assertEquals("no-subscription", notReplica.getDetails().get("reason"));
        assertEquals(false, notReplica.getDetails().get("subscriptionActive"));
    }

    @Test
    void negativeLagFromClockSkewIsUp() {
        subscription(true, true, 1_000);
        heartbeat(-250);
        Health skewed = indicator.health();
        assertEquals(Status.UP, skewed.getStatus());
        assertEquals(-250L, skewed.getDetails().get("lagMillis"));
    }

    @Test
    void noHeartbeatIsDown() {
        subscription(true, true, 1_000);
        when(jdbc.queryForList(eq(ReplicationHealthIndicator.LAG_QUERY))).thenReturn(List.of());

        Health none = indicator.health();

        assertEquals(Status.DOWN, none.getStatus());
        assertEquals("no-heartbeat", none.getDetails().get("reason"));
    }

    @Test
    void queryFailureIsDownWithReason() {
        when(jdbc.queryForList(anyString())).thenThrow(new DataAccessResourceFailureException("replica unreachable"));
        when(jdbc.queryForList(anyString(), anyString())).thenThrow(new DataAccessResourceFailureException("replica unreachable"));

        Health failed = indicator.health();

        assertEquals(Status.DOWN, failed.getStatus());
        assertEquals("DataAccessResourceFailureException", failed.getDetails().get("reason"));
    }

    @Test
    void lagGaugeReadsTheHeartbeatAge() {
        heartbeat(1_500);
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        new ReplicationLagMetrics(indicator).bindTo(meters);

        assertEquals(1_500.0, meters.get("oms.query.replication.lag").gauge().value());

        when(jdbc.queryForList(eq(ReplicationHealthIndicator.LAG_QUERY))).thenReturn(List.of());
        assertEquals(Double.NaN, meters.get("oms.query.replication.lag").gauge().value());
    }
}
