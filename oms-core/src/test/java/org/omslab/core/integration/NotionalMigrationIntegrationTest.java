package org.omslab.core.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * SPEC-0143 AC-7: changelog 031 on a database with filled orders. The database is migrated to the tag
 * just before the change and seeded; then the changelogs up to 039 run.
 */
@Tag("integration")
class NotionalMigrationIntegrationTest {

    static final MigrationDatabase postgres = MigrationDatabase.fresh("order_notional");

    static {
        migrateToTagAndSeed();
        postgres.migrateTo(MigrationDatabase.BEFORE_ORDER_VERSION_NAMES);
    }

    private final JdbcTemplate jdbc = postgres.jdbc();

    @Test
    void backfillsFromAppliedExecutions() {
        assertThat(notional("STANDALONE")).as("100 x 10 + 80 x 10.05: neither the busted nor the corrected fill counts")
                .isEqualByComparingTo("1804");
        assertThat(notional("M1")).as("exact to 16 decimals").isEqualByComparingTo("0.0000000100000001");
        assertThat(notional("M2")).isEqualByComparingTo("3400");
        assertThat(notional("CLIENT")).as("its market orders' fills")
                .isEqualByComparingTo("3400.0000000100000001");
        assertThat(notional("UNFILLED")).isEqualByComparingTo("0");
        assertThat(notional("ALL-BUSTED")).isEqualByComparingTo("0");
    }

    /** An earlier build inserts orders without the column. */
    @Test
    void anInsertWithoutTheColumnGivesZero() {
        jdbc.update("insert into orders (id, order_id, tx_nr) values (nextval('order_seq'), 'EARLIER-BUILD', 1)");

        assertThat(notional("EARLIER-BUILD")).isEqualByComparingTo("0");
    }

    private BigDecimal notional(String orderId) {
        return jdbc.queryForObject("select notional from orders where order_id = ?", BigDecimal.class, orderId);
    }

    private static void migrateToTagAndSeed() {
        try {
            postgres.migrateTo("before-031-order-notional");
            try (Connection connection = DriverManager.getConnection(
                            postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                    Statement statement = connection.createStatement()) {
                statement.execute("insert into orders (id, order_id, tx_nr, state, symbol, leg, root_order_id, parent_order_id) values "
                        + "(nextval('order_seq'), 'STANDALONE', 1, 'LIVE', 'MSFT', 'MKT', 'STANDALONE', null), "
                        + "(nextval('order_seq'), 'CLIENT', 1, 'LIVE', 'MSFT', 'CLI', 'CLIENT', null), "
                        + "(nextval('order_seq'), 'M1', 1, 'LIVE', 'MSFT', 'MKT', 'CLIENT', 'CLIENT'), "
                        + "(nextval('order_seq'), 'M2', 1, 'LIVE', 'MSFT', 'MKT', 'CLIENT', 'CLIENT'), "
                        + "(nextval('order_seq'), 'UNFILLED', 1, 'LIVE', 'MSFT', 'MKT', 'UNFILLED', null), "
                        + "(nextval('order_seq'), 'ALL-BUSTED', 1, 'LIVE', 'MSFT', 'MKT', 'ALL-BUSTED', null)");
                statement.execute("insert into executions (id, order_id, root_order_id, execid, last_qty, last_px, exec_type, status) values "
                        + "(nextval('execution_seq'), 'STANDALONE', 'STANDALONE', 'F1', 100, 10, 'F', 'APPLIED'), "
                        + "(nextval('execution_seq'), 'STANDALONE', 'STANDALONE', 'F2', 500, 99, 'F', 'BUSTED'), "
                        + "(nextval('execution_seq'), 'STANDALONE', 'STANDALONE', 'F3', 100, 10.05, 'F', 'CORRECTED'), "
                        + "(nextval('execution_seq'), 'STANDALONE', 'STANDALONE', 'F3-C', 80, 10.05, 'G', 'APPLIED'), "
                        + "(nextval('execution_seq'), 'M1', 'CLIENT', 'F1', 0.00000001, 1.00000001, 'F', 'APPLIED'), "
                        + "(nextval('execution_seq'), 'M2', 'CLIENT', 'F1', 20, 170, 'F', 'APPLIED'), "
                        + "(nextval('execution_seq'), 'M2', 'CLIENT', 'F2', 5, 170, 'F', 'BUSTED'), "
                        + "(nextval('execution_seq'), 'ALL-BUSTED', 'ALL-BUSTED', 'F1', 5, 170, 'F', 'BUSTED')");
            }
        } catch (Exception e) {
            throw new IllegalStateException("Could not prepare the database", e);
        }
    }
}
