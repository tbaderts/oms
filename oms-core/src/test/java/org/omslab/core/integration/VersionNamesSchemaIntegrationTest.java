package org.omslab.core.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * SPEC-0190 AC-10: in the migrated schema an order and its events have a {@code version}, and every other
 * column that holds an order's version is called {@code order_version}, with a prefix where it needs one.
 */
@Tag("integration")
class VersionNamesSchemaIntegrationTest {

    private static final List<String> OLD_NAMES = List.of(
            "tx_nr", "transaction", "caused_by_version", "busted_at_version", "aggregate_id", "aggregate_version", "event_version");

    private static final String COLUMNS = "select table_name || '.' || column_name from information_schema.columns "
            + "where table_schema = 'public' and table_name not like 'order\\_events\\_%' and ";

    @Test
    void noColumnHasAnOldName() {
        JdbcTemplate jdbc = migrated();

        assertThat(jdbc.queryForList(COLUMNS + "column_name = any (string_to_array(?, ','))", String.class, String.join(",", OLD_NAMES)))
                .isEmpty();
        assertThat(jdbc.queryForList(COLUMNS + "column_name ~ '(^|_)version$'", String.class)).containsExactlyInAnyOrder(
                "orders.version", "order_events.version", "order_events.schema_version",
                "order_events.caused_by_order_version", "order_event_keys.order_version",
                "executions.order_version", "executions.applied_at_order_version", "executions.reversed_at_order_version",
                "outbox.order_version", "command_log.order_version");
        assertThat(jdbc.queryForList(COLUMNS + "column_name = 'event_id'", String.class)).containsExactly("outbox.event_id");
        assertThat(jdbc.queryForList("select indexname from pg_indexes where schemaname = 'public' and indexname like '%aggregate%'", String.class)).isEmpty();
    }

    private static JdbcTemplate migrated() {
        MigrationDatabase db = MigrationDatabase.fresh("version_names_schema");
        db.migrateToHead();
        return db.jdbc();
    }
}
