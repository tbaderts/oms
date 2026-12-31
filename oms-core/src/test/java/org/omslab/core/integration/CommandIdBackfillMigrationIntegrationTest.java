package org.omslab.core.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Tag;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * SPEC-0018 AC-8: events written before the {@code command_id} column existed get it from their
 * stored command: it is what the refusal of a redelivery looks up.
 *
 * <p>The database is migrated to the tag just before the change, legacy rows are inserted, and only
 * then is the changelog applied up to 039, which refuses a database that holds orders.
 */
@Tag("integration")
class CommandIdBackfillMigrationIntegrationTest {

    private static final String ORDER_ID = "ORD-LEGACY-1";
    private static final String COMMAND_ID = "C-LEGACY";

    /** A fresh database in the shared container, not a container of its own (SPEC-0113). */
    static final MigrationDatabase postgres = MigrationDatabase.fresh("command_id_backfill");

    static {
        migrateToTagAndSeedLegacyEvents();
        postgres.migrateTo(MigrationDatabase.BEFORE_ORDER_VERSION_NAMES);
    }

    private final JdbcTemplate jdbcTemplate = postgres.jdbc();

    @Test
    void legacyEventsAreBackfilled() {
        assertEquals(
                COMMAND_ID,
                jdbcTemplate.queryForObject(
                        "select command_id from order_events where order_id = ? and version = 2",
                        String.class,
                        ORDER_ID));
        assertEquals(
                null,
                jdbcTemplate.queryForObject(
                        "select command_id from order_events where order_id = ? and version = 1",
                        String.class,
                        ORDER_ID));
    }

    private static void migrateToTagAndSeedLegacyEvents() {
        try {
            postgres.migrateTo("before-006-command-id");
            try (Connection connection =
                            DriverManager.getConnection(
                                    postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                    Statement statement = connection.createStatement()) {
                statement.execute(
                        "insert into order_events (id, order_id, version, event, transaction, resulting_state, time_stamp) values "
                                + "(nextval('order_event_seq'), '" + ORDER_ID + "', 1, 'NEW_ORDER', null, 'UNACK', now()), "
                                + "(nextval('order_event_seq'), '" + ORDER_ID + "', 2, 'CXL_REQUEST', "
                                + "'{\"type\":\"OrderCancelRequestCmd\",\"version\":\"1.0.0\",\"orderId\":\"" + ORDER_ID
                                + "\",\"commandId\":\"" + COMMAND_ID + "\"}'::jsonb, 'LIVE', now())");
            }
        } catch (Exception e) {
            throw new IllegalStateException("Could not prepare the legacy database", e);
        }
    }
}
