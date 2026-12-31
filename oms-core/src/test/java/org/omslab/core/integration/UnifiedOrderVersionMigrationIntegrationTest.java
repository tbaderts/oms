package org.omslab.core.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Tag;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * SPEC-0027 AC-4: orders written before the order version and the event version were unified get
 * the version of their latest event as {@code tx_nr} (0 without events), so the next event follows
 * the log with no gap and no duplicate.
 *
 * <p>The database is migrated to the tag just before the change, legacy rows are inserted, and only
 * then is the changelog applied up to 039, which refuses a database that holds orders.
 */
@Tag("integration")
class UnifiedOrderVersionMigrationIntegrationTest {

    private static final String WITH_EVENTS = "ORD-LEGACY-V";
    private static final String WITHOUT_EVENTS = "ORD-LEGACY-NONE";
    private static final String WITH_GAP = "ORD-LEGACY-GAP";

    /** A fresh database in the shared container, not a container of its own (SPEC-0113). */
    static final MigrationDatabase postgres = MigrationDatabase.fresh("unified_order_version");

    static {
        migrateToTagAndSeedLegacyOrders();
        postgres.migrateTo(MigrationDatabase.BEFORE_ORDER_VERSION_NAMES);
    }

    private final JdbcTemplate jdbcTemplate = postgres.jdbc();

    @Test
    void migrationSetsTxNrToTheLatestEventVersion() {
        assertEquals(3L, txNr(WITH_EVENTS), "the latest of events 1-3, not the old counter 7");
        assertEquals(0L, txNr(WITHOUT_EVENTS), "no events yet");
        assertEquals(5L, txNr(WITH_GAP), "the highest of 1, 2, 5: the next version cannot collide");
    }

    private long txNr(String orderId) {
        return jdbcTemplate.queryForObject("select tx_nr from orders where order_id = ?", Long.class, orderId);
    }

    private static void migrateToTagAndSeedLegacyOrders() {
        try {
            postgres.migrateTo("before-010-unified-order-version");
            try (Connection connection =
                            DriverManager.getConnection(
                                    postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                    Statement statement = connection.createStatement()) {
                // Hibernate's counter drifted from the log: 7 against three events.
                statement.execute(
                        "insert into orders (id, order_id, tx_nr, state) values "
                                + "(nextval('order_seq'), '" + WITH_EVENTS + "', 7, 'LIVE'), "
                                + "(nextval('order_seq'), '" + WITHOUT_EVENTS + "', 5, 'UNACK'), "
                                + "(nextval('order_seq'), '" + WITH_GAP + "', 2, 'LIVE')");
                statement.execute(
                        "insert into order_events (id, order_id, version, event, transaction, resulting_state, time_stamp) values "
                                + "(nextval('order_event_seq'), '" + WITH_EVENTS + "', 1, 'NEW_ORDER', null, 'UNACK', now()), "
                                + "(nextval('order_event_seq'), '" + WITH_EVENTS + "', 2, 'ACK', null, 'LIVE', now()), "
                                + "(nextval('order_event_seq'), '" + WITH_EVENTS + "', 3, 'ACK', null, 'LIVE', now()), "
                                + "(nextval('order_event_seq'), '" + WITH_GAP + "', 1, 'NEW_ORDER', null, 'UNACK', now()), "
                                + "(nextval('order_event_seq'), '" + WITH_GAP + "', 2, 'ACK', null, 'LIVE', now()), "
                                + "(nextval('order_event_seq'), '" + WITH_GAP + "', 5, 'ACK', null, 'LIVE', now())");
            }
        } catch (Exception e) {
            throw new IllegalStateException("Could not prepare the legacy database", e);
        }
    }
}
