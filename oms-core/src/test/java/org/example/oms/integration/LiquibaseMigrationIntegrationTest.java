package org.example.oms.integration;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.example.oms.OmsApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import liquibase.Scope;
import liquibase.command.CommandScope;
import liquibase.resource.ClassLoaderResourceAccessor;

@SpringBootTest(classes = OmsApplication.class)
@Tag("integration")
class LiquibaseMigrationIntegrationTest {

    /** A fresh database in the shared container, not a container of its own (SPEC-0113). */
    static final MigrationDatabase postgres = MigrationDatabase.fresh("liquibase");

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);

        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("kafka.enabled", () -> "false");
    }

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void liquibaseAppliesBaselineSchema() {
        assertTableExists("databasechangelog");
        assertTableExists("orders");
        assertTableExists("executions");
        assertTableExists("order_events");
        assertTableExists("outbox");
        assertTableDoesNotExist("order_messages");
        assertConstraintExists("uq_orders_session_cl_ord_id");
        assertConstraintExists("uq_executions_order_id_execid");
        assertConstraintExists("uq_order_events_order_id_version");
        assertConstraintExists("uq_order_events_order_id_command_id");

        Integer count = jdbcTemplate.queryForObject(
                "select count(*) from databasechangelog where id = ?",
                Integer.class,
                "001-create-sequences");
        assertEquals(1, count);
    }

    /** SPEC-0023: an order can carry the values a pending replace asks for. */
    @Test
    void ordersHavePendingReplaceColumns() {
        assertColumnType("orders", "pending_order_qty", "numeric");
        assertColumnType("orders", "pending_price", "numeric");
        assertEquals(1, jdbcTemplate.queryForObject(
                "select count(*) from databasechangelog where id = '024-orders-pending-replace'", Integer.class));
    }

    /**
     * SPEC-0089 AC-9: the never-written tif_timestamp column is gone, and the expiry poll's
     * (state, expire_time) index exists.
     */
    @Test
    void ordersHasNoTifTimestampColumn() {
        assertEquals(0, jdbcTemplate.queryForObject(
                "select count(*) from information_schema.columns where table_schema = 'public' "
                        + "and table_name = 'orders' and column_name = 'tif_timestamp'",
                Integer.class));
        assertColumnType("orders", "expire_time", "timestamp with time zone");
        assertEquals(1, jdbcTemplate.queryForObject(
                "select count(*) from pg_indexes where tablename = 'orders' and indexname = 'idx_orders_state_expire_time'",
                Integer.class));
    }

    /**
     * SPEC-0021: the replication heartbeat table exists, empty (no seed row, so a replica's initial
     * copy cannot collide), with a single-row primary key, and it is published with the history
     * tables (this database runs context "primary", so it has publication oms_history).
     */
    @Test
    void replicationHeartbeatTableIsCreatedEmpty() {
        assertTableExists("replication_heartbeat");
        assertColumnType("replication_heartbeat", "beat_at", "timestamp with time zone");
        assertEquals(0, jdbcTemplate.queryForObject("select count(*) from replication_heartbeat", Integer.class));
        assertEquals(1, jdbcTemplate.queryForObject(
                "select count(*) from pg_publication_tables where pubname = 'oms_history' and tablename = 'replication_heartbeat'",
                Integer.class));
        org.junit.jupiter.api.Assertions.assertThrows(
                org.springframework.dao.DataIntegrityViolationException.class,
                () -> jdbcTemplate.update("insert into replication_heartbeat (id, beat_at) values (2, now())"));
    }

    /**
     * Order state is persisted by name, not by enum ordinal. Persisting it as an ordinal meant
     * inserting a value into the State enum would silently relabel every stored order.
     */
    @Test
    void orderStateColumnsArePersistedAsText() {
        assertColumnType("orders", "state", "character varying");
        assertColumnType("orders", "cancel_state", "character varying");
    }

    /** tx_nr backs the JPA @Version column, so it must be present and non-null on every row. */
    @Test
    void orderVersionColumnIsNotNull() {
        String nullable = jdbcTemplate.queryForObject(
                "select is_nullable from information_schema.columns "
                        + "where table_schema = 'public' and table_name = 'orders' and column_name = 'tx_nr'",
                String.class);
        assertEquals("NO", nullable);
    }

    /** SPEC-0020: the outbox carries any typed payload, and the fill projection has its table (renamed in SPEC-0045). */
    @Test
    void projectionSchemaIsApplied() {
        assertColumnType("outbox", "payload", "bytea");
        assertColumnType("outbox", "payload_type", "character varying");
        assertTableExists("order_execution_projection");
        assertTableDoesNotExist("order_execution_view");
        assertConstraintExists("uq_order_execution_projection_order_id_execid");
        assertColumnType("order_execution_projection", "trade_date", "date");
        String nullable = jdbcTemplate.queryForObject(
                "select is_nullable from information_schema.columns "
                        + "where table_schema = 'public' and table_name = 'order_execution_projection' and column_name = 'order_version'",
                String.class);
        assertEquals("NO", nullable);
    }

    /** SPEC-0039: every price and quantity column has the one precision of every layer. */
    @Test
    void priceAndQuantityColumnsAreNumeric18By8() {
        Map<String, List<String>> columns = Map.of(
                "orders", List.of("order_qty", "cash_order_qty", "place_qty", "cum_qty", "leaves_qty", "alloc_qty",
                        "strike_price", "price", "stop_px"),
                "executions", List.of("avg_px", "cum_qty", "last_px", "last_qty", "leaves_qty", "day_order_qty",
                        "day_cum_qty", "day_avg_px"),
                "order_execution_projection", List.of("price", "order_qty", "last_qty", "last_px", "cum_qty", "leaves_qty",
                        "avg_px"));
        columns.forEach((table, names) -> names.forEach(column -> assertEquals(
                "18,8",
                jdbcTemplate.queryForObject(
                        "select numeric_precision || ',' || numeric_scale from information_schema.columns "
                                + "where table_schema = 'public' and table_name = ? and column_name = ?",
                        String.class, table, column),
                () -> table + "." + column)));
    }

    /** SPEC-0026: the relay's held-aggregate check probes the outbox by topic and aggregate id. */
    @Test
    void outboxHasTopicAggregateIndex() {
        String definition = jdbcTemplate.queryForObject(
                "select coalesce(max(indexdef), '') from pg_indexes "
                        + "where schemaname = 'public' and tablename = 'outbox' and indexname = 'idx_outbox_topic_aggregate_id'",
                String.class);
        assertTrue(definition.contains("(topic, aggregate_id)"), () -> "index definition: " + definition);
    }

    /** SPEC-0046: every command attempt is logged; read per order in received order. */
    @Test
    void commandLogTableIsApplied() {
        assertTableExists("command_log");
        assertColumnType("command_log", "received_at", "timestamp with time zone");
        assertColumnType("command_log", "event_version", "bigint");
        for (String column : List.of("type", "received_at", "source", "outcome", "logged_at")) {
            assertEquals(
                    "NO",
                    jdbcTemplate.queryForObject(
                            "select is_nullable from information_schema.columns where table_schema = 'public'"
                                    + " and table_name = 'command_log' and column_name = ?",
                            String.class,
                            column),
                    column);
        }
        String index = jdbcTemplate.queryForObject(
                "select coalesce(max(indexdef), '') from pg_indexes where schemaname = 'public'"
                        + " and indexname = 'idx_command_log_order_id_received_at'",
                String.class);
        assertTrue(index.contains("(order_id, received_at)"), () -> "index definition: " + index);
    }

    /**
     * SPEC-0146 AC-11: changelog 032 on a command log with rows, in a database of its own: they keep
     * their values and get an empty payload, and the rollback takes only the column away.
     */
    @Test
    void commandLogRowsKeepTheirValuesAndGetAnEmptyPayload() throws Exception {
        MigrationDatabase db = MigrationDatabase.fresh("command_log_payload");
        liquibase("updateToTag", db, "before-032-command-log-payload");
        JdbcTemplate upgraded = new JdbcTemplate(new DriverManagerDataSource(db.getJdbcUrl(), db.getUsername(), db.getPassword()));
        upgraded.update("insert into command_log (id, command_id, type, order_id, received_at, source, principal, outcome, "
                + "reason, event_version, logged_at) values "
                + "(1, 'C-1', 'OrderAcceptCmd', 'O-1', now(), 'KAFKA', 'sim-1', 'APPLIED', null, 2, now()), "
                + "(2, 'C-2', 'OrderCancelRequestCmd', 'O-1', now(), 'REST', 'trader-1', 'REFUSED', 'not allowed', null, now())");
        List<Map<String, Object>> before = upgraded.queryForList("select * from command_log order by id");

        liquibase("update", db, null);

        List<Map<String, Object>> after = upgraded.queryForList("select * from command_log order by id");
        assertEquals(2, after.size());
        for (Map<String, Object> row : after) {
            assertTrue(row.containsKey("payload"), "the column exists");
            assertNull(row.remove("payload"));
        }
        assertEquals(before, after);

        liquibase("rollback", db, "before-032-command-log-payload");
        assertEquals(before, upgraded.queryForList("select * from command_log order by id"));
    }

    private static void liquibase(String command, MigrationDatabase db, String tag) throws Exception {
        Scope.child(Map.of(Scope.Attr.resourceAccessor.name(), new ClassLoaderResourceAccessor()), () -> {
            CommandScope scope = new CommandScope(command)
                    .addArgumentValue("changelogFile", "db/changelog/db.changelog-master.yaml")
                    .addArgumentValue("url", db.getJdbcUrl())
                    .addArgumentValue("username", db.getUsername())
                    .addArgumentValue("password", db.getPassword());
            if (tag != null) {
                scope.addArgumentValue("tag", tag);
            }
            scope.execute();
        });
    }

    /**
     * SPEC-0103: per-account pre-trade limits, the MARKET order's reference price, the exposure index,
     * and default USD limits for every seeded account (the repository's tests, scripts and load suite).
     */
    @Test
    void accountLimitsAreAppliedAndSeededForEveryAccount() {
        assertTableExists("account_limit");
        assertColumnType("account_limit", "max_order_qty", "numeric");
        assertColumnType("account_limit", "max_order_notional", "numeric");
        assertColumnType("account_limit", "max_open_exposure", "numeric");
        assertColumnType("orders", "reference_px", "numeric");
        assertConstraintExists("ck_account_limit_positive");
        assertConstraintExists("fk_account_limit_account");
        String index = jdbcTemplate.queryForObject(
                "select coalesce(max(indexdef), '') from pg_indexes where schemaname = 'public'"
                        + " and indexname = 'idx_orders_account_state'",
                String.class);
        assertTrue(index.contains("(account, state)"), () -> "index definition: " + index);

        for (String account : List.of("load-account", "ACC-PERF", "ACC-SMOKE", "ACC-EXP", "ACC-1", "A1")) {
            Map<String, Object> limit = jdbcTemplate.queryForMap(
                    "select max_order_qty, max_order_notional, max_open_exposure, currency from account_limit"
                            + " where account = ?",
                    account);
            assertEquals(0, new java.math.BigDecimal("10000000").compareTo((java.math.BigDecimal) limit.get("max_order_qty")), account);
            assertEquals(0, new java.math.BigDecimal("1000000000").compareTo((java.math.BigDecimal) limit.get("max_order_notional")), account);
            assertEquals(0, new java.math.BigDecimal("10000000000000").compareTo((java.math.BigDecimal) limit.get("max_open_exposure")), account);
            assertEquals("USD", limit.get("currency"), account);
        }
        assertEquals(
                jdbcTemplate.queryForObject("select count(*) from account", Long.class),
                jdbcTemplate.queryForObject("select count(*) from account_limit", Long.class));
    }

    private void assertTableExists(String tableName) {
        Integer exists = jdbcTemplate.queryForObject(
                "select count(*) from information_schema.tables where table_schema = 'public' and table_name = ?",
                Integer.class,
                tableName);
        assertEquals(1, exists, () -> "Expected table to exist: " + tableName);
    }

    private void assertTableDoesNotExist(String tableName) {
        Integer exists = jdbcTemplate.queryForObject(
                "select count(*) from information_schema.tables where table_schema = 'public' and table_name = ?",
                Integer.class,
                tableName);
        assertEquals(0, exists, () -> "Expected table to have been dropped: " + tableName);
    }

    private void assertColumnType(String tableName, String columnName, String expectedType) {
        String actual = jdbcTemplate.queryForObject(
                "select data_type from information_schema.columns "
                        + "where table_schema = 'public' and table_name = ? and column_name = ?",
                String.class,
                tableName,
                columnName);
        assertEquals(expectedType, actual, () -> tableName + "." + columnName);
    }

    private void assertConstraintExists(String constraintName) {
        Integer exists = jdbcTemplate.queryForObject(
                "select count(*) from pg_constraint where conname = ?",
                Integer.class,
                constraintName);
        assertEquals(1, exists, () -> "Expected constraint to exist: " + constraintName);
    }
}
