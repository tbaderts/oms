package org.example.oms.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.Map;

import org.example.oms.OmsApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;

import liquibase.Scope;
import liquibase.command.CommandScope;
import liquibase.resource.ClassLoaderResourceAccessor;

/**
 * SPEC-0022 AC-2 and AC-11: changelog 023 on an existing database. Orders stored before order trees
 * become standalone market orders that are their own root; an order that already named a root keeps
 * it; the event log gains the tree columns, null on old rows.
 *
 * <p>The database is migrated to the tag just before the change, legacy rows are inserted, and only
 * then does Spring start and apply the rest of the changelog, as a real upgrade would.
 */
@SpringBootTest(classes = OmsApplication.class)
@Tag("integration")
class OrderTreeMigrationIntegrationTest {

    private static final String STANDALONE = "ORD-LEGACY-ROOT";
    private static final String CHILD = "ORD-LEGACY-CHILD";

    static final PostgreSQLContainer<?> postgres =
            new PostgreSQLContainer<>("postgres:16-alpine")
                    .withDatabaseName("oms")
                    .withUsername("oms")
                    .withPassword("oms");

    static {
        postgres.start();
        migrateToTagAndSeedLegacyOrders();
    }

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("kafka.enabled", () -> "false");
    }

    @Autowired private JdbcTemplate jdbc;

    @Test
    void backfillsLegAndRoot() {
        Map<String, Object> standalone = orderRow(STANDALONE);
        assertEquals("MKT", standalone.get("leg"));
        assertEquals(STANDALONE, standalone.get("root_order_id"), "a legacy order is its own root");

        Map<String, Object> child = orderRow(CHILD);
        assertEquals("MKT", child.get("leg"));
        assertEquals(STANDALONE, child.get("root_order_id"), "a root it already named is kept");

        assertEquals(0, jdbc.queryForObject("select count(*) from orders where leg is null or root_order_id is null", Integer.class));
    }

    /** Design D11: an order's avgPx is backfilled from its applied fills; without fills it stays null. */
    @Test
    void backfillsAvgPxFromAppliedFills() {
        BigDecimal avgPx = jdbc.queryForObject("select avg_px from orders where order_id = ?", BigDecimal.class, STANDALONE);
        assertEquals(0, new BigDecimal("17.5").compareTo(avgPx), "(100 x 10 + 300 x 20) / 400; the busted fill does not count");
        assertEquals(null, jdbc.queryForObject("select avg_px from orders where order_id = ?", BigDecimal.class, CHILD));
    }

    @Test
    void eventLogGainsTreeColumnsNullOnOldRows() {
        List<Map<String, Object>> columns = jdbc.queryForList(
                "select column_name, data_type, is_nullable from information_schema.columns "
                        + "where table_name = 'order_events' and column_name in ('root_order_id', 'caused_by_order_id', 'caused_by_version') "
                        + "order by column_name");
        assertEquals(3, columns.size(), columns::toString);
        columns.forEach(c -> assertEquals("YES", c.get("is_nullable"), c::toString));
        assertEquals("bigint", columns.stream().filter(c -> "caused_by_version".equals(c.get("column_name")))
                .findFirst().orElseThrow().get("data_type"));

        assertEquals(1, jdbc.queryForObject(
                "select count(*) from pg_indexes where indexname = 'idx_order_events_root_order_id'", Integer.class));
        Map<String, Object> old = jdbc.queryForMap(
                "select root_order_id, caused_by_order_id, caused_by_version from order_events where order_id = ?", STANDALONE);
        old.values().forEach(v -> assertEquals(null, v, "old event rows keep null: " + old));
    }

    private Map<String, Object> orderRow(String orderId) {
        return jdbc.queryForMap("select leg, root_order_id from orders where order_id = ?", orderId);
    }

    private static void migrateToTagAndSeedLegacyOrders() {
        try {
            Scope.child(
                    Map.of(Scope.Attr.resourceAccessor.name(), new ClassLoaderResourceAccessor()),
                    () -> new CommandScope("updateToTag")
                            .addArgumentValue("changelogFile", "db/changelog/db.changelog-master.yaml")
                            .addArgumentValue("url", postgres.getJdbcUrl())
                            .addArgumentValue("username", postgres.getUsername())
                            .addArgumentValue("password", postgres.getPassword())
                            .addArgumentValue("contexts", "primary")
                            .addArgumentValue("tag", "before-023-order-trees")
                            .execute());
            try (Connection connection =
                            DriverManager.getConnection(
                                    postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                    Statement statement = connection.createStatement()) {
                statement.execute(
                        "insert into orders (id, order_id, tx_nr, state, symbol, leg, root_order_id) values "
                                + "(nextval('order_seq'), '" + STANDALONE + "', 1, 'LIVE', 'MSFT', null, null), "
                                + "(nextval('order_seq'), '" + CHILD + "', 1, 'LIVE', 'MSFT', null, '" + STANDALONE + "')");
                statement.execute(
                        "insert into order_events (id, order_id, version, event, resulting_state, time_stamp) values "
                                + "(nextval('order_event_seq'), '" + STANDALONE + "', 1, 'NEW_ORDER', 'UNACK', now())");
                statement.execute(
                        "insert into executions (id, order_id, execid, last_qty, last_px, exec_type, status) values "
                                + "(nextval('execution_seq'), '" + STANDALONE + "', 'F-1', 100, 10, 'F', 'APPLIED'), "
                                + "(nextval('execution_seq'), '" + STANDALONE + "', 'F-2', 300, 20, 'F', 'APPLIED'), "
                                + "(nextval('execution_seq'), '" + STANDALONE + "', 'F-3', 500, 99, 'F', 'BUSTED')");
            }
        } catch (Exception e) {
            throw new IllegalStateException("Could not prepare the legacy database", e);
        }
    }
}
