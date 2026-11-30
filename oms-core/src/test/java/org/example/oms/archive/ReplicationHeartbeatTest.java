package org.example.oms.archive;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/**
 * SPEC-0021: the primary's replication heartbeat. It writes only once the replica has the table and
 * the subscription covers it, so it never sends the replica a change for a table it lacks, which would
 * stall the apply worker for every published table.
 */
class ReplicationHeartbeatTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final AtomicBoolean replicaReady = new AtomicBoolean();
    private final ReplicationHeartbeat heartbeat =
            new ReplicationHeartbeat(jdbc, meters, Clock.systemUTC(), replicaReady::get);

    @Test
    void waitsUntilTheReplicaIsReady() {
        heartbeat.beat();
        verify(jdbc, never()).update(ReplicationHeartbeat.UPSERT);

        replicaReady.set(true);
        heartbeat.beat();
        verify(jdbc, times(1)).update(ReplicationHeartbeat.UPSERT);
    }

    @Test
    void aFailedBeatIsCountedAndTheNextOneTriesAgain() {
        replicaReady.set(true);
        when(jdbc.update(ReplicationHeartbeat.UPSERT))
                .thenThrow(new DataAccessResourceFailureException("primary unreachable"))
                .thenReturn(1);

        heartbeat.beat();
        heartbeat.beat();

        assertEquals(1.0, meters.counter("oms.replica.heartbeat.failures").count());
        verify(jdbc, times(2)).update(ReplicationHeartbeat.UPSERT);
    }
}
