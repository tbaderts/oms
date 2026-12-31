package org.omslab.core.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.omslab.common.model.marketdata.Instrument;
import org.omslab.common.model.marketdata.InstrumentListing;
import org.omslab.core.archive.ReplicaDatabase;
import org.omslab.core.archive.ReplicaSchema;
import org.omslab.core.service.instrument.InstrumentListingClient;
import org.omslab.core.service.instrument.InstrumentSync;
import org.omslab.core.service.instrument.InstrumentSync.Outcome;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/**
 * SPEC-0182 AC-9, AC-15: the archive replica, which the query service reads, receives the instruments the
 * sync changes, on a new installation and on one whose replica holds the rows of changelogs 027 and
 * 029, also after a rollback and a second upgrade, and the order history keeps arriving. No Spring context: only the two databases, Liquibase,
 * {@link ReplicaSchema} and {@link InstrumentSync}.
 */
@Tag("integration")
class InstrumentReplicationIntegrationTest {

    /** AC-9's limit for a change; the initial copy has the replication budget. */
    private static final Duration LIMIT = Duration.ofSeconds(10);
    private static final int MIGRATED = 14_571;
    private static final Map<String, Object> BEFORE = Map.of("tag", InstrumentSyncMigrationIntegrationTest.TAG_BEFORE);

    private static final String SUBSCRIBED = "select count(*) from pg_subscription_rel where srrelid = 'instrument'::regclass";
    private static final String COPIED = SUBSCRIBED + " and srsubstate = 'r'";

    private String world;
    /** What this version runs; an upgrade with orders in it needs the state before 039 (SPEC-0190). */
    private String changelog = MigrationDatabase.CHANGELOG;
    private MigrationDatabase primary;
    private ReplicaDatabase replica;
    private JdbcTemplate jdbc;

    private void start(String name) {
        world = name;
        primary = MigrationDatabase.fresh(name);
        DriverManagerDataSource source =
                new DriverManagerDataSource(primary.getJdbcUrl(), primary.getUsername(), primary.getPassword());
        jdbc = new JdbcTemplate(source);
        String conninfo = "host=" + AbstractKafkaPostgresIntegrationTest.PRIMARY_ALIAS + " port=5432 dbname=oms_mig_" + name
                + " user=" + primary.getUsername() + " password=" + primary.getPassword();
        replica = new ReplicaDatabase(new ReplicaDatabase.ReplicaProperties(ReplicaTestSupport.databaseUrl(name),
                ReplicaTestSupport.replica.getUsername(), ReplicaTestSupport.replica.getPassword(), conninfo,
                "oms_history_" + name));
    }

    @AfterEach
    void stop() {
        replica.close();
        ReplicaTestSupport.dropSubscription(world);
    }

    @Test
    void newInstallation() throws Exception {
        start("instrument_repl_new");
        migratePrimary("update", Map.of());

        startOmsCore();

        assertChangesReachTheReplica("F", "NEWCO");
    }

    /** Every instance prepares the replica at its start: a second one waits, so it cannot empty what the first has copied. */
    @Test
    void twoInstancesStartTogether() throws Exception {
        start("instrument_repl_two");
        migratePrimary("update", Map.of());
        migrateReplica("update", Map.of());
        ReplicaDatabase.ReplicaProperties p = replica.properties();
        ReplicaSchema second = new ReplicaSchema(replica, jdbc, changelog);
        CompletableFuture<Void> start;
        try (Connection first = DriverManager.getConnection(p.url(), p.username(), p.password());
                Statement statement = first.createStatement()) {
            statement.execute("select pg_advisory_lock(hashtext('oms_replica_schema'))");
            start = CompletableFuture.runAsync(() -> second.run(null));
            Await.until("the second instance waits", TestWindows.REPLICATION, () -> onReplica("select count(*) from pg_locks "
                    + "where locktype = 'advisory' and not granted and database = "
                    + "(select oid from pg_database where datname = current_database())") == 1);
            assertEquals(MIGRATED, onReplica("select count(*) from instrument"), "not emptied yet");
            assertEquals(0, onReplica(SUBSCRIBED));
        }
        start.join();

        assertTrue(second.ready());
        awaitCopy();
        assertChangesReachTheReplica("F", "NEWCO");
    }

    /**
     * An old version that starts after the primary was upgraded subscribes to the table without emptying
     * it, so the copy fails on the rows of 027 and 029 again and again. The next new version repairs it.
     */
    @Test
    void failedCopyIsRepaired() throws Exception {
        start("instrument_repl_failed");
        migratePrimary("updateToTag", BEFORE);
        migrateReplica("updateToTag", BEFORE);
        subscribeAsBefore();
        migratePrimary("update", Map.of());
        refreshAsBefore();
        jdbc.update("update instrument set active = false where symbol = 'IBM'");
        Await.until("the copy is tried", TestWindows.REPLICATION, () -> onReplica(COPIED.replace("= 'r'", "= 'd'")) == 1);

        startOmsCore();

        assertSameInstruments();
        assertChangesReachTheReplica("F", "NEWCO");
    }

    @Test
    void upgradedInstallation() throws Exception {
        start("instrument_repl_upgrade");
        changelog = MigrationDatabase.CHANGELOG_UP_TO_038;
        migratePrimary("updateToTag", BEFORE);
        migrateReplica("updateToTag", BEFORE);
        subscribeAsBefore();
        assertOrderHistoryArrives();
        assertEquals(MIGRATED, onReplica("select count(*) from instrument"), "the replica's own rows, from 027 and 029");

        // The primary is upgraded and syncs while the replica is not migrated yet, e.g. was unreachable
        // at that start: the new publication must not stop the order history (design D-5).
        migratePrimary("update", Map.of());
        assertEquals(Outcome.APPLIED, sync("AAPL", "EARLYCO"));
        assertOrderHistoryArrives();

        startOmsCore();

        assertEquals(0, onReplica("select count(*) from instrument where symbol = 'AAPL' and active"));
        assertEquals(1, onReplica("select count(*) from instrument where symbol = 'EARLYCO' and active"));
        assertChangesReachTheReplica("F", "NEWCO");
    }

    /** AC-15: the subscription still knows the table, so PostgreSQL does not copy it again. */
    @Test
    void upgradeAfterRollbackOfBoth() throws Exception {
        start("instrument_repl_both");
        changelog = MigrationDatabase.CHANGELOG_UP_TO_038;
        migratePrimary("update", Map.of());
        startOmsCore();
        assertChangesReachTheReplica("F", "NEWCO");

        migrateReplica("rollback", BEFORE, "replica,replica_drained");
        migratePrimary("rollback", BEFORE);
        migratePrimary("update", Map.of());
        startOmsCore();

        assertSameInstruments();
        assertChangesReachTheReplica("F", "NEXTCO");
    }

    /**
     * AC-15: the old version's start drops the table from the subscription; the replica keeps its rows and
     * its changelog. Except for changelog 038 (SPEC-0191), which must be rolled back on the replica first:
     * the primary publishes a table again that the replica would lack.
     */
    @Test
    void upgradeAfterRollbackOfThePrimary() throws Exception {
        start("instrument_repl_primary");
        changelog = MigrationDatabase.CHANGELOG_UP_TO_038;
        migratePrimary("update", Map.of());
        startOmsCore();
        assertChangesReachTheReplica("F", "NEWCO");

        migrateReplica("rollback", Map.of("tag", "before-038-drop-order-execution-projection"), "replica,replica_drained");
        migratePrimary("rollback", BEFORE);
        refreshAsBefore();
        jdbc.update("update instrument set active = false where symbol = 'IBM'");
        migratePrimary("update", Map.of());
        startOmsCore();

        assertSameInstruments();
        assertChangesReachTheReplica("F", "NEXTCO");
    }

    private void assertSameInstruments() throws Exception {
        String rows = "select symbol, name, active from instrument order by symbol";
        Await.until("the same instruments on both", TestWindows.REPLICATION,
                () -> jdbc.queryForList(rows).equals(replica.jdbc().queryForList(rows)));
        assertEquals(1, onReplica("select count(*) from instrument where symbol = 'F' and active"));
    }

    /** What oms-core does with the replica at start-up, up to the end of the initial copy. */
    private void startOmsCore() throws Exception {
        ReplicaSchema schema = new ReplicaSchema(replica, jdbc, changelog);
        schema.run(null);
        assertTrue(schema.ready());
        awaitCopy();
    }

    private void awaitCopy() throws Exception {
        int rows = jdbc.queryForObject("select count(*) from instrument", Integer.class);
        Await.until("the instruments' initial copy", TestWindows.REPLICATION,
                () -> onReplica(COPIED) == 1 && onReplica("select count(*) from instrument") == rows);
    }

    /** The version before 036: it subscribes, or refreshes the subscription, and never empties a table. */
    private void subscribeAsBefore() {
        ReplicaDatabase.ReplicaProperties p = replica.properties();
        writable().execute("CREATE SUBSCRIPTION " + p.subscription() + " CONNECTION '" + p.primaryConninfo()
                + "' PUBLICATION oms_history WITH (copy_data = true)");
    }

    private void refreshAsBefore() {
        writable().execute("ALTER SUBSCRIPTION " + replica.properties().subscription()
                + " REFRESH PUBLICATION WITH (copy_data = true)");
    }

    private void assertChangesReachTheReplica(String delisted, String added) throws Exception {
        assertEquals(1, onReplica("select count(*) from instrument where symbol = '" + delisted + "' and active"));

        assertEquals(Outcome.APPLIED, sync(delisted, added));

        Await.until("both changes on the replica", LIMIT, () ->
                onReplica("select count(*) from instrument where symbol = '" + delisted + "' and not active") == 1
                        && onReplica("select count(*) from instrument where symbol = '" + added + "' and active") == 1);
        assertOrderHistoryArrives();
    }

    /** Applies the primary's current instruments without {@code delisted} and with {@code added}. */
    private Outcome sync(String delisted, String added) {
        List<Instrument> listed = new java.util.ArrayList<>(jdbc.query(
                "select symbol, name from instrument where listed and active and symbol <> ?",
                (rs, n) -> Instrument.builder().symbol(rs.getString(1)).name(rs.getString(2)).build(), delisted));
        listed.add(Instrument.builder().symbol(added).name("New Company").build());
        InstrumentListingClient priceService = new InstrumentListingClient(null) {
            @Override
            public Optional<InstrumentListing> fetch() {
                return Optional.of(InstrumentListing.builder().downloadedAt(OffsetDateTime.now()).instruments(listed).build());
            }
        };
        return new InstrumentSync(priceService, jdbc, new DataSourceTransactionManager(jdbc.getDataSource()), null,
                new SimpleMeterRegistry(), Clock.systemUTC(), true, new BigDecimal("0.10"), Duration.ofDays(7)).run();
    }

    private void assertOrderHistoryArrives() throws Exception {
        String orderId = "IR-" + UUID.randomUUID();
        jdbc.update("insert into order_events (id, order_id, version, event, resulting_state, time_stamp) "
                + "values (nextval('order_event_seq'), ?, 1, 'NEW_ORDER', 'UNACK', now())", orderId);
        Await.until(orderId + " on the replica", TestWindows.REPLICATION,
                () -> onReplica("select count(*) from order_events where order_id = '" + orderId + "'") == 1);
    }

    private int onReplica(String sql) {
        return replica.jdbc().queryForObject(sql, Integer.class);
    }

    /** ReplicaDatabase is read-only; setting up the old installation needs to write. */
    private JdbcTemplate writable() {
        ReplicaDatabase.ReplicaProperties p = replica.properties();
        return new JdbcTemplate(new DriverManagerDataSource(p.url(), p.username(), p.password()));
    }

    private void migratePrimary(String command, Map<String, Object> arguments) throws Exception {
        migrate(primary.getJdbcUrl(), primary.getUsername(), primary.getPassword(), command, "primary", arguments);
    }

    private void migrateReplica(String command, Map<String, Object> arguments) throws Exception {
        migrateReplica(command, arguments, "replica");
    }

    private void migrateReplica(String command, Map<String, Object> arguments, String contexts) throws Exception {
        ReplicaDatabase.ReplicaProperties p = replica.properties();
        migrate(p.url(), p.username(), p.password(), command, contexts, arguments);
    }

    private void migrate(String url, String user, String password, String command, String context,
            Map<String, Object> arguments) throws Exception {
        Map<String, Object> all = new java.util.HashMap<>(arguments);
        all.put("contexts", context);
        all.put("changelogFile", changelog);
        InstrumentSyncMigrationIntegrationTest.migrate(url, user, password, command, all);
    }
}
