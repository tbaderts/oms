package org.example.oms.integration;

import static org.assertj.core.api.Assertions.assertThat;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import com.zaxxer.hikari.HikariDataSource;

/**
 * SPEC-0136 AC-1: with nothing configured, every pooled session carries the default limits on its
 * waits, and a caller waits at most five seconds for a connection. This class sets none of the
 * {@code oms.database} values, so what it reads are the defaults of application.yml.
 */
class DatabaseTimeoutDefaultsIntegrationTest extends AbstractKafkaPostgresIntegrationTest {

    @Autowired
    private DataSource dataSource;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void pooledSessionsCarryTheDefaults() throws java.sql.SQLException {
        assertThat(jdbc.queryForObject("show lock_timeout", String.class)).isEqualTo("3s");
        assertThat(jdbc.queryForObject("show statement_timeout", String.class)).isEqualTo("30s");
        assertThat(jdbc.queryForObject("show idle_in_transaction_session_timeout", String.class)).isEqualTo("1min");

        assertThat(dataSource.unwrap(HikariDataSource.class).getConnectionTimeout()).isEqualTo(5_000);
    }

    /** The limits are the session's defaults, not a SET: a RESET inside a transaction keeps them. */
    @Test
    void theLimitsSurviveAReset() {
        String afterReset = jdbc.execute((java.sql.Connection connection) -> {
            try (java.sql.Statement statement = connection.createStatement()) {
                statement.execute("reset all");
                try (java.sql.ResultSet shown = statement.executeQuery("show lock_timeout")) {
                    shown.next();
                    return shown.getString(1);
                }
            }
        });

        assertThat(afterReset).isEqualTo("3s");
    }
}
