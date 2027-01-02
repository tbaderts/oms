package org.omslab.core.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.omslab.core.archive.ArchivePreconditions;
import org.omslab.core.archive.ReplicaVerifier;
import org.omslab.core.archive.RetentionJob;
import org.omslab.core.archive.RetentionJob.Outcome;
import org.omslab.core.service.leadership.Leadership;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/**
 * SPEC-0204 AC-4: the id of an archived order stays used, and the primary knows it without the replica. A world of
 * its own, because the test takes its replica away.
 */
class ArchivedOrderIdIntegrationTest extends AbstractArchiveIntegrationTest {

    private static final String WORLD = "archived_ids";
    private static final String REPLICA_DATABASE = "replica_" + WORLD;

    @Autowired PlatformTransactionManager transactionManager;
    @Autowired Leadership leadership;

    @DynamicPropertySource
    static void ownWorld(DynamicPropertyRegistry registry) {
        archiveWorld(registry, WORLD);
        registry.add("spring.kafka.consumer.group-id", () -> "oms-" + WORLD);
    }

    @AfterAll
    static void dropSubscription() {
        ReplicaTestSupport.dropSubscription(WORLD);
    }

    @Test
    void archivedOrderIdIsRefusedWhileTheReplicaIsAway() throws Exception {
        String archived = closedFilledOrder();
        awaitReplicated(archived);
        assertThat(archive(archived)).isEqualTo(Outcome.ARCHIVED);
        assertThat(count(jdbc, "orders", archived)).isZero();
        String commandId = "REUSE-" + UUID.randomUUID();

        takeReplicaAway();
        try {
            assertThatThrownBy(() -> replica.jdbc().queryForObject("select 1", Integer.class)).as("the replica is away").isNotNull();

            send(archived, OrderIdReuseIntegrationTest.kafkaCreate(commandId, archived, "CL-" + UUID.randomUUID()));

            awaitUntil(() -> !logged(commandId).isEmpty(), "the create logged");
            assertThat(logged(commandId)).singleElement().satisfies(entry -> {
                assertThat(entry.get("outcome")).isEqualTo("REFUSED");
                assertThat((String) entry.get("reason")).contains("orderId " + archived + " is already used by another order");
            });
            assertThat(count(jdbc, "orders", archived)).isZero();
            assertThat(count(jdbc, "order_events", archived)).isZero();
        } finally {
            bringReplicaBack();
        }

        String later = closedFilledOrder();
        awaitReplicated(later);
        assertThat(archive(later)).isEqualTo(Outcome.ARCHIVED);
        assertThat(logged(commandId)).as("one attempt").hasSize(1);
        assertThat(TestConsumers.count(commandTopic + ".oms-core.DLT", r -> archived.equals(r.key()))).as("dead letters").isZero();
    }

    private Outcome archive(String orderId) {
        return new RetentionJob(jdbc, transactionManager, leadership, Optional.of(new ReplicaVerifier(jdbc, replica.jdbc())),
                new ArchivePreconditions(Optional.empty(), false), new SimpleMeterRegistry(), Clock.systemUTC(),
                true, 0, 500, false).run().get(orderId);
    }

    private List<Map<String, Object>> logged(String commandId) {
        return jdbc.queryForList("select outcome, reason from command_log where command_id = ? order by id", commandId);
    }

    /** The replica's database refuses connections, and the open ones, replication's included, end. */
    private static void takeReplicaAway() {
        JdbcTemplate admin = replicaServer();
        admin.execute("alter database " + REPLICA_DATABASE + " allow_connections false");
        admin.queryForList("select pg_terminate_backend(pid) from pg_stat_activity where datname = ?", REPLICA_DATABASE);
    }

    private static void bringReplicaBack() {
        replicaServer().execute("alter database " + REPLICA_DATABASE + " allow_connections true");
    }

    /** A connection to another database of the replica's server. */
    private static JdbcTemplate replicaServer() {
        var server = ReplicaTestSupport.replica;
        return new JdbcTemplate(new DriverManagerDataSource(server.getJdbcUrl(), server.getUsername(), server.getPassword()));
    }
}
