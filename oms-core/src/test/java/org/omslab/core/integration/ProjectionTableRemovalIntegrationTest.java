package org.omslab.core.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.omslab.core.archive.ReplicaDatabase;
import org.omslab.core.archive.ReplicaSchema;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * SPEC-0191 AC-4: changelog 038 removes {@code order_execution_projection} from the primary and the
 * replica, and the replica drops it only once it has applied everything the primary wrote before. No
 * Spring context: only the two databases, Liquibase and {@link ReplicaSchema}.
 */
@Tag("integration")
class ProjectionTableRemovalIntegrationTest {

    private static final Map<String, Object> BEFORE = Map.of("tag", "before-038-drop-order-execution-projection");
    private static final String TABLE = "order_execution_projection";
    private static final List<String> KEPT = List.of("orders", "order_events", "order_event_keys", "executions");

    private String world;
    /** What this version runs; an upgrade with orders in it needs the state before 039 (SPEC-0190). */
    private String changelog = MigrationDatabase.CHANGELOG;
    private MigrationDatabase primary;
    private JdbcTemplate jdbc;
    /** Null in the tests that need the primary only. */
    private ReplicaDatabase replica;

    @AfterEach
    void stop() {
        if (replica != null) {
            replica.close();
            ReplicaTestSupport.dropSubscription(world);
        }
    }

    @Test
    void rollbackRestoresTheSchema() throws Exception {
        startPrimary("prj_rollback");
        migratePrimary("updateToTag", BEFORE);
        List<String> before = structure(jdbc);
        assertTrue(before.size() > 35, "columns, constraints, indexes, sequence, publication: " + before);

        migratePrimary("update", Map.of());
        assertEquals(List.of(), structure(jdbc), "nothing named after the table is left");

        migratePrimary("rollback", BEFORE);
        assertEquals(before, structure(jdbc));
        migratePrimary("update", Map.of());
        assertEquals(List.of(), structure(jdbc), "and it can be removed again");
    }

    @Test
    void upgradeRemovesTheTableFromBothDatabases() throws Exception {
        startBoth("prj_upgrade");
        List<String> orders = List.of(filledOrder(), filledOrder());
        awaitOnReplica(orders.getLast());
        awaitInitialCopy();
        Map<String, List<String>> before = keptRows(jdbc);
        assertEquals(before, keptRows(replica.jdbc()), "the same history on both");

        migratePrimary("update", Map.of());
        startOmsCore();

        assertEquals(List.of(), structure(jdbc), "gone from the primary, its sequence and publication entry included");
        assertEquals(List.of(), structure(replica.jdbc()), "gone from the replica");
        assertEquals(before, keptRows(jdbc), "orders, events and executions unchanged");
        assertEquals(before, keptRows(replica.jdbc()), "on the replica too");
        assertHistoryArrives();
    }

    /**
     * The replica has not applied the old version's last fills when the primary drops the table. Dropping it
     * on the replica now would stop replication of every table, so it stays until a later start. The replica
     * even holds a heartbeat from the future: the primary's clock was set back meanwhile.
     */
    @Test
    void aReplicaThatIsBehindKeepsTheTableUntilItHasCaughtUp() throws Exception {
        startBoth("prj_behind");
        beat("now() + interval '1 hour'");
        awaitOnReplica(filledOrder());
        awaitInitialCopy();
        ReplicaDatabase.ReplicaProperties p = replica.properties();
        try (Connection reader = DriverManager.getConnection(p.url(), p.username(), p.password());
                Statement lock = reader.createStatement()) {
            reader.setAutoCommit(false);
            lock.execute("lock table orders in share mode"); // holds up what replication writes
            filledOrder();
            beat("now()"); // behind the fill, so the replica still holds the later one
            migratePrimary("update", Map.of());

            startOmsCore();

            assertTrue(exists(replica.jdbc()), "kept: the late fill is still on its way");
            assertFalse(exists(jdbc), "the primary does not wait for the replica");
            reader.rollback();
        }
        assertHistoryArrives();

        startOmsCore();

        assertFalse(exists(replica.jdbc()), "dropped at the next start");
        assertHistoryArrives();
    }

    /** Nothing is on its way to a replica that was never subscribed, so it does not even need the primary's marker. */
    @Test
    void aNewReplicaNeverHasTheTable() throws Exception {
        startPrimary("prj_new");
        connectReplica("prj_new");
        migratePrimary("update", Map.of());

        startOmsCore();

        assertFalse(exists(replica.jdbc()));
        assertEquals(0, jdbc.queryForObject("select count(*) from replication_heartbeat", Integer.class), "no marker written");
        assertHistoryArrives();
    }

    /** The replica first: once the primary publishes the table again, a replica without it would stop. */
    @Test
    void afterARollbackOfBothTheTableIsRemovedAgain() throws Exception {
        startBoth("prj_again");
        awaitInitialCopy();
        migratePrimary("update", Map.of());
        startOmsCore();
        assertFalse(exists(replica.jdbc()));

        migrateReplica("rollback", BEFORE, "replica,replica_drained");
        migratePrimary("rollback", BEFORE);
        assertTrue(exists(replica.jdbc()) && exists(jdbc));
        refreshAsBefore();
        awaitOnReplica(filledOrder());

        migratePrimary("update", Map.of());
        startOmsCore();

        assertFalse(exists(replica.jdbc()));
        assertHistoryArrives();
    }

    /**
     * The replica was behind and still has the table with its rows, while the primary's comes back empty and
     * counts its ids from 1 again. A row left on the replica would clash with a new one and stop replication.
     */
    @Test
    void aRollbackEmptiesATableTheReplicaHasKept() throws Exception {
        startBoth("prj_kept");
        awaitOnReplica(filledOrder());
        migratePrimary("update", Map.of());
        migrateReplica("update", Map.of(), "replica");
        assertTrue(exists(replica.jdbc()), "not drained, so kept");

        migrateReplica("rollback", BEFORE, "replica,replica_drained");
        migratePrimary("rollback", BEFORE);
        refreshAsBefore();

        awaitOnReplica(filledOrder());
        assertHistoryArrives();
    }

    /**
     * Someone reads the table on the replica, such as a dump: the start goes on without dropping it. It also
     * subscribes a replica that has the table but lost its subscription, as after an invalidated slot.
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aReaderOfTheTableDoesNotHoldUpTheStart(boolean subscribed) throws Exception {
        startBoth("prj_reader_" + subscribed);
        awaitInitialCopy();
        awaitOnReplica(filledOrder());
        migratePrimary("update", Map.of());
        if (!subscribed) {
            ReplicaTestSupport.dropSubscription(world);
            writable().execute("TRUNCATE orders, executions, order_events, order_event_keys, order_execution_projection");
        }
        ReplicaDatabase.ReplicaProperties p = replica.properties();
        try (Connection reader = DriverManager.getConnection(p.url(), p.username(), p.password());
                Statement read = reader.createStatement()) {
            reader.setAutoCommit(false);
            read.execute("lock table order_execution_projection in access share mode");

            CompletableFuture.runAsync(this::startOmsCore).get(60, TimeUnit.SECONDS);

            assertTrue(exists(replica.jdbc()), "kept while it is read");
        }
        startOmsCore();

        assertFalse(exists(replica.jdbc()), "dropped at the next start");
        assertHistoryArrives();
    }

    // --- helpers -------------------------------------------------------------------------------

    private void startPrimary(String name) {
        world = name;
        primary = MigrationDatabase.fresh(name);
        jdbc = new JdbcTemplate(
                new DriverManagerDataSource(primary.getJdbcUrl(), primary.getUsername(), primary.getPassword()));
    }

    private void connectReplica(String name) {
        String conninfo = "host=" + AbstractKafkaPostgresIntegrationTest.PRIMARY_ALIAS + " port=5432 dbname=oms_mig_" + name
                + " user=" + primary.getUsername() + " password=" + primary.getPassword();
        replica = new ReplicaDatabase(new ReplicaDatabase.ReplicaProperties(ReplicaTestSupport.databaseUrl(name),
                ReplicaTestSupport.replica.getUsername(), ReplicaTestSupport.replica.getPassword(), conninfo,
                "oms_history_" + name));
    }

    /** Both databases as the version before 038 leaves them, the replica subscribed. */
    private void startBoth(String name) throws Exception {
        changelog = MigrationDatabase.CHANGELOG_UP_TO_038;
        startPrimary(name);
        connectReplica(name);
        migratePrimary("updateToTag", BEFORE);
        migrateReplica("updateToTag", BEFORE, "replica");
        writable().execute("TRUNCATE TABLE instrument");
        writable().execute("CREATE SUBSCRIPTION " + replica.properties().subscription() + " CONNECTION '"
                + replica.properties().primaryConninfo() + "' PUBLICATION oms_history WITH (copy_data = true)");
    }

    /** What oms-core does with the replica at start-up. */
    private void startOmsCore() {
        ReplicaSchema schema = new ReplicaSchema(replica, jdbc, changelog);
        schema.run(null);
        assertTrue(schema.ready());
    }

    /** An order with its fill as the old version stored them, the projection row included. */
    private String filledOrder() {
        String orderId = "PR-" + UUID.randomUUID();
        jdbc.update("insert into orders (id, order_id, session_id, cl_ord_id, state, tx_nr) "
                + "values (nextval('order_seq'), ?, 'SES-PR', ?, 'FILLED', 2)", orderId, "CL-" + orderId);
        jdbc.update("insert into executions (id, execid, order_id, last_qty, last_px, order_version, status) "
                + "values (nextval('execution_seq'), ?, ?, 10, 170, 2, 'APPLIED')", orderId + "-F1", orderId);
        event(orderId);
        jdbc.update("insert into order_execution_projection (id, order_id, execid, order_version, projected_at) "
                + "values (nextval('order_execution_projection_seq'), ?, ?, 2, now())", orderId, orderId + "-F1");
        return orderId;
    }

    private void beat(String time) {
        jdbc.update("insert into replication_heartbeat (id, beat_at) values (1, " + time + ") "
                + "on conflict (id) do update set beat_at = excluded.beat_at");
    }

    private void event(String orderId) {
        jdbc.update("insert into order_events (id, order_id, version, event, resulting_state, time_stamp) "
                + "values (nextval('order_event_seq'), ?, 1, 'NEW_ORDER', 'UNACK', now())", orderId);
    }

    /** Waits for the last row {@link #filledOrder()} writes. */
    private void awaitOnReplica(String orderId) throws Exception {
        Await.until(orderId + " on the replica", TestWindows.REPLICATION, () -> replica.jdbc().queryForObject(
                "select count(*) from order_execution_projection where order_id = ?", Integer.class, orderId) == 1);
    }

    /** Every table is copied by a worker of its own; ReplicaSchema takes the replica for behind until the last is done. */
    private void awaitInitialCopy() throws Exception {
        Await.until("the initial copy", TestWindows.REPLICATION, () -> replica.jdbc().queryForObject(
                "select count(*) > 0 and bool_and(srsubstate = 'r') from pg_subscription_rel", Boolean.class));
    }

    /** Replication of the other tables goes on. */
    private void assertHistoryArrives() throws Exception {
        String orderId = "PR-" + UUID.randomUUID();
        event(orderId);
        Await.until(orderId + " on the replica", TestWindows.REPLICATION, () -> replica.jdbc().queryForObject(
                "select count(*) from order_events where order_id = ?", Integer.class, orderId) == 1);
    }

    private static Map<String, List<String>> keptRows(JdbcTemplate db) {
        Map<String, List<String>> rows = new java.util.TreeMap<>();
        for (String table : KEPT) {
            rows.put(table, db.queryForList("select to_jsonb(t)::text from " + table + " t order by 1", String.class));
        }
        assertTrue(rows.values().stream().noneMatch(List::isEmpty), "every table holds rows: " + rows);
        return rows;
    }

    private static boolean exists(JdbcTemplate db) {
        return db.queryForObject("select to_regclass('" + TABLE + "') is not null", Boolean.class);
    }

    /** Everything that belongs to the table: columns, constraints, indexes, its sequence and its publication. */
    private static List<String> structure(JdbcTemplate db) {
        List<String> structure = new ArrayList<>();
        for (String sql : List.of(
                "select ordinal_position || ' ' || column_name || ' ' || data_type || ' ' || coalesce(character_maximum_length, 0)"
                        + " || ' ' || coalesce(numeric_precision, 0) || ',' || coalesce(numeric_scale, 0) || ' ' || is_nullable"
                        + " from information_schema.columns where table_name = '" + TABLE + "' order by ordinal_position",
                "select conname || ' ' || pg_get_constraintdef(oid) from pg_constraint where conname like '%" + TABLE
                        + "%' and contype <> 'n' order by 1",
                "select indexdef from pg_indexes where tablename = '" + TABLE + "' order by 1",
                "select sequencename || ' ' || start_value || ' ' || increment_by || ' ' || cache_size from pg_sequences"
                        + " where sequencename like '" + TABLE + "%'",
                "select pubname from pg_publication_tables where tablename = '" + TABLE + "'")) {
            structure.addAll(db.queryForList(sql, String.class));
        }
        return structure;
    }

    /** The old version at its start: it subscribes to the tables that are published by now. */
    private void refreshAsBefore() {
        writable().execute("ALTER SUBSCRIPTION " + replica.properties().subscription()
                + " REFRESH PUBLICATION WITH (copy_data = true)");
    }

    /** ReplicaDatabase is read-only; playing the old version needs to write. */
    private JdbcTemplate writable() {
        ReplicaDatabase.ReplicaProperties p = replica.properties();
        return new JdbcTemplate(new DriverManagerDataSource(p.url(), p.username(), p.password()));
    }

    private void migratePrimary(String command, Map<String, Object> arguments) throws Exception {
        migrate(primary.getJdbcUrl(), primary.getUsername(), primary.getPassword(), command, "primary", arguments);
    }

    private void migrateReplica(String command, Map<String, Object> arguments, String contexts) throws Exception {
        ReplicaDatabase.ReplicaProperties p = replica.properties();
        migrate(p.url(), p.username(), p.password(), command, contexts, arguments);
    }

    private void migrate(String url, String user, String password, String command, String contexts,
            Map<String, Object> arguments) throws Exception {
        Map<String, Object> all = new java.util.HashMap<>(arguments);
        all.put("contexts", contexts);
        all.put("changelogFile", changelog);
        InstrumentSyncMigrationIntegrationTest.migrate(url, user, password, command, all);
    }
}
