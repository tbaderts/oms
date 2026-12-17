package org.example.oms.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.boot.liquibase.autoconfigure.LiquibaseConnectionDetails;

/**
 * SPEC-0136 AC-9: Liquibase migrates on a connection of its own, whose URL carries the lock limit
 * and switches the statement and idle limits off.
 */
class MigrationConnectionTest {

    private static final String OPTIONS = "-c lock_timeout=3000 -c statement_timeout=0 -c idle_in_transaction_session_timeout=0";

    @Test
    void appendsTheOptionsToAUrlWithoutAQueryString() {
        String url = MigrationConnection.withOptions("jdbc:postgresql://db:5432/oms", 3000);

        assertTrue(url.startsWith("jdbc:postgresql://db:5432/oms?options="), url);
        assertEquals(OPTIONS, optionsTheDriverReads(url));
    }

    @Test
    void appendsTheOptionsToAUrlWithAQueryString() {
        String url = MigrationConnection.withOptions("jdbc:postgresql://db:5432/oms?sslmode=require", 3000);

        assertTrue(url.startsWith("jdbc:postgresql://db:5432/oms?sslmode=require&options="), url);
        assertEquals(OPTIONS, optionsTheDriverReads(url));
    }

    private static JdbcConnectionDetails pool() {
        return new JdbcConnectionDetails() {
            @Override
            public String getUsername() {
                return "oms";
            }

            @Override
            public String getPassword() {
                return "secret";
            }

            @Override
            public String getJdbcUrl() {
                return "jdbc:postgresql://db:5432/oms";
            }
        };
    }

    @Test
    void usesThePoolsCredentials() {
        LiquibaseConnectionDetails migration = new MigrationConnection().liquibaseConnectionDetails(pool(), 500, "", "", "");

        assertEquals("oms", migration.getUsername());
        assertEquals("secret", migration.getPassword());
        assertEquals("-c lock_timeout=500 -c statement_timeout=0 -c idle_in_transaction_session_timeout=0",
                optionsTheDriverReads(migration.getJdbcUrl()));
        assertEquals("org.postgresql.Driver", migration.getDriverClassName());
    }

    /**
     * A deployment that migrates with a role or URL of its own (spring.liquibase.url, user, password)
     * keeps them: this bean replaces Spring Boot's, which would have read them.
     */
    @Test
    void usesLiquibasesOwnUrlAndCredentialsWhenSet() {
        LiquibaseConnectionDetails own = new MigrationConnection().liquibaseConnectionDetails(
                pool(), 500, "jdbc:postgresql://ddl:5432/oms?sslmode=require", "migrator", "m-secret");

        assertTrue(own.getJdbcUrl().startsWith("jdbc:postgresql://ddl:5432/oms?sslmode=require&options="), own.getJdbcUrl());
        assertEquals("-c lock_timeout=500 -c statement_timeout=0 -c idle_in_transaction_session_timeout=0",
                optionsTheDriverReads(own.getJdbcUrl()));
        assertEquals("migrator", own.getUsername());
        assertEquals("m-secret", own.getPassword());

        LiquibaseConnectionDetails userOnly = new MigrationConnection().liquibaseConnectionDetails(pool(), 500, "", "migrator", "");

        assertTrue(userOnly.getJdbcUrl().startsWith("jdbc:postgresql://db:5432/oms?options="), userOnly.getJdbcUrl());
        assertEquals("migrator", userOnly.getUsername());
        assertEquals("secret", userOnly.getPassword(), "the pool's, as none is set for Liquibase");
    }

    /**
     * The value of the URL's options parameter, URL-decoded as pgjdbc decodes it. The driver is a
     * runtime dependency, so it is not called here; PoolAndStatementTimeoutIntegrationTest shows
     * what a session opened with this URL answers.
     */
    private static String optionsTheDriverReads(String url) {
        String encoded = url.substring(url.indexOf("options=") + "options=".length());
        assertTrue(encoded.indexOf('&') < 0 && encoded.indexOf(' ') < 0, "one encoded parameter, the last: " + url);
        return URLDecoder.decode(encoded, StandardCharsets.UTF_8);
    }
}
