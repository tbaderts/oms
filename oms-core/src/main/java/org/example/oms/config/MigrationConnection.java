package org.example.oms.config;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.boot.liquibase.autoconfigure.LiquibaseConnectionDetails;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Gives Liquibase a connection of its own (SPEC-0136). The pool's sessions cancel a statement that
 * runs longer than {@code oms.database.statement-timeout-ms}, and a migration may legitimately run
 * longer: building an index, rewriting a table. Its connection goes to the same database with the
 * same credentials, and its URL switches the statement and idle limits off. It keeps the lock
 * limit: DDL that waits for a table lock makes every later reader of that table wait behind it.
 *
 * <p>Spring Boot runs the changelog on a connection it opens from these details, not on the pool,
 * as soon as they name a URL. This bean takes the place of Boot's own, which reads
 * {@code spring.liquibase.url}, {@code user} and {@code password}; so a deployment that migrates
 * with a URL or role of its own keeps them: each is used when set, the pool's value otherwise.
 */
@Configuration
@ConditionalOnProperty(prefix = "spring.liquibase", name = "enabled", havingValue = "true", matchIfMissing = true)
public class MigrationConnection {

    @Bean
    LiquibaseConnectionDetails liquibaseConnectionDetails(
            JdbcConnectionDetails pool,
            @Value("${oms.database.lock-timeout-ms}") long lockTimeoutMs,
            @Value("${spring.liquibase.url:}") String ownUrl,
            @Value("${spring.liquibase.user:}") String ownUser,
            @Value("${spring.liquibase.password:}") String ownPassword) {
        String url = withOptions(ownUrl.isBlank() ? pool.getJdbcUrl() : ownUrl, lockTimeoutMs);
        String username = ownUser.isBlank() ? pool.getUsername() : ownUser;
        String password = ownPassword.isBlank() ? pool.getPassword() : ownPassword;
        return new LiquibaseConnectionDetails() {
            @Override
            public String getUsername() {
                return username;
            }

            @Override
            public String getPassword() {
                return password;
            }

            @Override
            public String getJdbcUrl() {
                return url;
            }
        };
    }

    /**
     * The URL with the migration session's limits as its {@code options} parameter. Neither the
     * pool's URL nor Liquibase's own has such a parameter already: {@link DatabaseTimeoutGuard}
     * refuses one in either.
     */
    static String withOptions(String jdbcUrl, long lockTimeoutMs) {
        String options = "-c lock_timeout=" + lockTimeoutMs
                + " -c statement_timeout=0 -c idle_in_transaction_session_timeout=0";
        String encoded = URLEncoder.encode(options, StandardCharsets.UTF_8).replace("+", "%20");
        return jdbcUrl + (jdbcUrl.contains("?") ? "&" : "?") + "options=" + encoded;
    }
}
