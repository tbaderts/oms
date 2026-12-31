package org.omslab.core.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Tag;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * SPEC-0069 AC-5: fills stored before executions carried an instrument get their order's.
 *
 * <p>The database is migrated to the tag just before the change, legacy rows are inserted, and only
 * then is the changelog applied up to 039, which refuses a database that holds orders.
 */
@Tag("integration")
class ExecutionInstrumentMigrationIntegrationTest {

    private static final String SYMBOL_ONLY = "ORD-LEGACY-SYM";
    private static final String WITH_ISIN = "ORD-LEGACY-ISIN";
    private static final String GONE = "ORD-LEGACY-GONE";

    /** A fresh database in the shared container, not a container of its own (SPEC-0113). */
    static final MigrationDatabase postgres = MigrationDatabase.fresh("execution_instrument");

    static {
        migrateToTagAndSeedLegacyFills();
        postgres.migrateTo(MigrationDatabase.BEFORE_ORDER_VERSION_NAMES);
    }

    private final JdbcTemplate jdbcTemplate = postgres.jdbc();

    @Test
    void legacyFillsGetTheirOrdersInstrument() {
        Map<String, Object> msft = instrumentOf(SYMBOL_ONLY, "S-1");
        assertEquals("MSFT", msft.get("symbol"));
        assertNull(msft.get("security_id"), "the order has no securityId");
        assertNull(msft.get("security_id_source"));

        for (String execId : new String[] {"I-1", "I-2"}) {
            Map<String, Object> intc = instrumentOf(WITH_ISIN, execId);
            assertEquals("INTC", intc.get("symbol"), execId);
            assertEquals("US4581401001", intc.get("security_id"), execId);
            assertEquals("ISIN", intc.get("security_id_source"), execId);
        }

        Map<String, Object> orphan = instrumentOf(GONE, "G-1");
        assertNull(orphan.get("symbol"), "its order is no longer stored: nothing to copy");
    }

    private Map<String, Object> instrumentOf(String orderId, String execId) {
        return jdbcTemplate.queryForMap(
                "select symbol, security_id, security_id_source from executions where order_id = ? and execid = ?",
                orderId, execId);
    }

    private static void migrateToTagAndSeedLegacyFills() {
        try {
            postgres.migrateTo("before-019-execution-instrument");
            try (Connection connection =
                            DriverManager.getConnection(
                                    postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                    Statement statement = connection.createStatement()) {
                statement.execute(
                        "insert into orders (id, order_id, tx_nr, state, symbol, security_id, security_id_source) values "
                                + "(nextval('order_seq'), '" + SYMBOL_ONLY + "', 3, 'FILLED', 'MSFT', null, null), "
                                + "(nextval('order_seq'), '" + WITH_ISIN + "', 4, 'FILLED', 'INTC', 'US4581401001', 'ISIN')");
                statement.execute(
                        "insert into executions (id, order_id, execid, last_qty, last_px, exec_type, status) values "
                                + "(nextval('execution_seq'), '" + SYMBOL_ONLY + "', 'S-1', 100, 420.00, 'F', 'APPLIED'), "
                                + "(nextval('execution_seq'), '" + WITH_ISIN + "', 'I-1', 40, 30.00, 'F', 'APPLIED'), "
                                + "(nextval('execution_seq'), '" + WITH_ISIN + "', 'I-2', 60, 30.10, 'F', 'APPLIED'), "
                                + "(nextval('execution_seq'), '" + GONE + "', 'G-1', 10, 5.00, 'F', 'APPLIED')");
            }
        } catch (Exception e) {
            throw new IllegalStateException("Could not prepare the legacy database", e);
        }
    }
}
