package org.omslab.core.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.omslab.core.archive.ReplicaDatabase;
import org.omslab.core.archive.ReplicaSchema;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import liquibase.Scope;
import liquibase.command.CommandScope;
import liquibase.resource.ClassLoaderResourceAccessor;

/**
 * SPEC-0190 AC-11, AC-13: changelog 039 refuses a database that holds orders and changes nothing in it, on
 * the primary and on the replica; on an empty one it can be rolled back. No Spring context.
 */
@Tag("integration")
class OrderVersionNamesMigrationIntegrationTest {

    private static final String BEFORE = MigrationDatabase.BEFORE_ORDER_VERSION_NAMES;
    /** 039 alone: a rollback would undo later changelogs before 039 can refuse it. */
    private static final String AFTER = MigrationDatabase.BEFORE_ORDER_ID_USED_ONCE;

    private static final Map<String, String> ROW_IN = Map.of(
            "orders", "insert into orders (id, order_id, tx_nr) values (1, 'OLD-1', 3)",
            "order_events", "insert into order_events (id, order_id, version, event, resulting_state, time_stamp) "
                    + "values (1, 'OLD-1', 1, 'NEW_ORDER', 'UNACK', now())",
            "executions", "insert into executions (id, order_id, execid) values (1, 'OLD-1', 'E-1')",
            "outbox", "insert into outbox (id, aggregate_type, aggregate_id, topic, aggregate_version, created_at, attempts) "
                    + "values (1, 'ORDER', 'OLD-1', 'orders', 1, now(), 0)",
            "command_log", "insert into command_log (id, type, received_at, source, outcome, logged_at) "
                    + "values (1, 'OrderAcceptCmd', now(), 'REST', 'REFUSED', now())");

    /** Migrated to just before 039 once, for all tests; each leaves it there, and empty. */
    private static MigrationDatabase db;

    @BeforeAll
    static void migrateToBefore() {
        db = MigrationDatabase.fresh("version_names");
        db.migrateTo(BEFORE);
    }

    /** AC-11: a row in any of the five tables is enough. */
    @ParameterizedTest
    @ValueSource(strings = {"orders", "order_events", "executions", "outbox", "command_log"})
    void refusesADatabaseWithOrders(String table) {
        db.jdbc().update(ROW_IN.get(table));
        List<String> structure = structure(db.jdbc());
        List<String> rows = rows(db.jdbc(), table);

        assertThatThrownBy(db::migrateToHead).hasStackTraceContaining("holds orders of an older version")
                .hasStackTraceContaining("Resetting the database").hasStackTraceContaining("local-docker-stack.md");

        assertThat(structure(db.jdbc())).isEqualTo(structure);
        assertThat(rows(db.jdbc(), table)).hasSize(1).isEqualTo(rows);
        db.jdbc().update("delete from " + table);
    }

    /** AC-11: the start of oms-core goes on, but the replica is not ready, so archiving refuses. */
    @Test
    void refusesAReplicaWithOrders() throws Exception {
        var container = ReplicaTestSupport.replica;
        String url = ReplicaTestSupport.databaseUrl("version_names_replica");
        migrateReplicaToBefore(url);
        JdbcTemplate replica = new JdbcTemplate(new DriverManagerDataSource(url, container.getUsername(), container.getPassword()));
        replica.update(ROW_IN.get("orders"));
        List<String> structure = structure(replica);

        Logger logger = (Logger) LoggerFactory.getLogger(ReplicaSchema.class);
        ListAppender<ILoggingEvent> logged = new ListAppender<>();
        logged.start();
        logger.addAppender(logged);
        try (ReplicaDatabase database = new ReplicaDatabase(new ReplicaDatabase.ReplicaProperties(
                url, container.getUsername(), container.getPassword(), "host=unused", "oms_history_version_names"))) {
            ReplicaSchema schema = new ReplicaSchema(database, db.jdbc());
            schema.run(null);

            assertThat(schema.ready()).isFalse();
        } finally {
            logger.detachAppender(logged);
        }
        assertThat(logged.list).extracting(ILoggingEvent::getFormattedMessage)
                .anyMatch(line -> line.contains("archiving will refuse") && line.contains("holds orders of an older version"));
        assertThat(structure(replica)).isEqualTo(structure);
        assertThat(replica.queryForObject("select tx_nr from orders", Long.class)).isEqualTo(3);
    }

    @Test
    void rollbackRestoresTheOldNames() {
        List<String> before = structure(db.jdbc());

        db.migrateTo(AFTER);
        List<String> after = structure(db.jdbc());
        assertThat(after).isNotEqualTo(before);
        db.jdbc().update("insert into orders (id, order_id, version) values (1, 'NEW-1', 3)");
        assertThatThrownBy(() -> db.rollBackTo(BEFORE)).hasStackTraceContaining("holds orders that the older version cannot read");
        assertThat(structure(db.jdbc())).as("refused before anything changed").isEqualTo(after);

        db.jdbc().update("delete from orders");
        db.rollBackTo(BEFORE);
        assertThat(structure(db.jdbc())).isEqualTo(before);
        // The trigger of the old version works again.
        db.jdbc().update(ROW_IN.get("order_events"));
        assertThat(db.jdbc().queryForObject("select version from order_event_keys", Long.class)).isEqualTo(1);
        db.jdbc().update("delete from order_events");
        assertThat(db.jdbc().queryForObject("select count(*) from order_event_keys", Long.class)).isZero();

        db.migrateTo(AFTER);
        assertThat(structure(db.jdbc())).isEqualTo(after);
        db.rollBackTo(BEFORE);
    }

    /** AC-13: the column stays, the index is gone from the table and every partition. */
    @Test
    void noIndexOnTheRootOrderId() {
        String indexes = "select count(*) from pg_indexes where tablename like 'order\\_events%' and indexdef like '%root_order_id%'";
        assertThat(db.jdbc().queryForObject(indexes, Integer.class)).as("before: the table and its partitions").isGreaterThan(1);

        db.migrateTo(AFTER);

        assertThat(db.jdbc().queryForObject(indexes, Integer.class)).isZero();
        assertThat(db.jdbc().queryForObject("select count(*) from information_schema.columns "
                + "where table_name = 'order_events' and column_name = 'root_order_id'", Integer.class)).isEqualTo(1);
        db.rollBackTo(BEFORE);
    }

    private static List<String> rows(JdbcTemplate db, String table) {
        return db.queryForList("select to_jsonb(t)::text from " + table + " t", String.class);
    }

    /** Columns, indexes, functions and sequences; not the order of the columns, which a rollback cannot restore. */
    private static List<String> structure(JdbcTemplate db) {
        List<String> structure = new ArrayList<>();
        for (String sql : List.of(
                "select table_name || '.' || column_name || ' ' || data_type || ' ' || is_nullable || ' ' || coalesce(column_default, '') "
                        + "from information_schema.columns where table_schema = 'public' and table_name not like 'databasechangelog%' order by 1",
                "select indexdef from pg_indexes where schemaname = 'public' and tablename not like 'databasechangelog%' order by 1",
                "select proname || ' ' || prosrc from pg_proc where pronamespace = 'public'::regnamespace order by 1",
                "select sequencename || ' ' || increment_by from pg_sequences where schemaname = 'public' order by 1")) {
            structure.addAll(db.queryForList(sql, String.class));
        }
        return structure;
    }

    private static void migrateReplicaToBefore(String url) throws Exception {
        Scope.child(Map.of(Scope.Attr.resourceAccessor.name(), new ClassLoaderResourceAccessor()),
                () -> new CommandScope("updateToTag")
                        .addArgumentValue("changelogFile", "db/changelog/db.changelog-master.yaml")
                        .addArgumentValue("url", url)
                        .addArgumentValue("username", ReplicaTestSupport.replica.getUsername())
                        .addArgumentValue("password", ReplicaTestSupport.replica.getPassword())
                        .addArgumentValue("contexts", "replica")
                        .addArgumentValue("tag", BEFORE)
                        .execute());
    }
}
