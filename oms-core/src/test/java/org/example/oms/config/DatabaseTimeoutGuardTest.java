package org.example.oms.config;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

/**
 * SPEC-0136: the limits on a pooled session's waits must fit each other and the outbox relay, or
 * oms-core refuses to start and names the settings.
 */
class DatabaseTimeoutGuardTest {

    /** The defaults of application.yml, with the relay running. */
    private static MockEnvironment defaults() {
        return new MockEnvironment()
                .withProperty(DatabaseTimeoutGuard.LOCK_TIMEOUT, "3000")
                .withProperty(DatabaseTimeoutGuard.STATEMENT_TIMEOUT, "30000")
                .withProperty(DatabaseTimeoutGuard.IDLE_IN_TRANSACTION_TIMEOUT, "60000")
                .withProperty(DatabaseTimeoutGuard.CONNECTION_TIMEOUT, "5000")
                .withProperty(DatabaseTimeoutGuard.DRAIN_TIMEOUT, "30000")
                .withProperty("kafka.enabled", "true");
    }

    private static IllegalStateException refused(MockEnvironment environment) {
        return assertThrows(IllegalStateException.class, () -> new DatabaseTimeoutGuard(environment).afterPropertiesSet());
    }

    @Test
    void startsWithTheDefaults() {
        assertDoesNotThrow(() -> new DatabaseTimeoutGuard(defaults()).afterPropertiesSet());
    }

    /** AC-8: the relay awaits the broker inside its transaction; a lower idle limit would end its session. */
    @Test
    void refusesAnIdleLimitNotAboveTheDrainTimeout() {
        IllegalStateException below = refused(defaults().withProperty(DatabaseTimeoutGuard.IDLE_IN_TRANSACTION_TIMEOUT, "20000"));

        assertTrue(below.getMessage().contains(DatabaseTimeoutGuard.IDLE_IN_TRANSACTION_TIMEOUT), below.getMessage());
        assertTrue(below.getMessage().contains(DatabaseTimeoutGuard.DRAIN_TIMEOUT), below.getMessage());
        assertTrue(below.getMessage().contains("20000"), below.getMessage());
        assertTrue(below.getMessage().contains("30000"), below.getMessage());

        // Equal is not above.
        refused(defaults().withProperty(DatabaseTimeoutGuard.IDLE_IN_TRANSACTION_TIMEOUT, "30000"));
        // A longer drain needs a longer idle limit.
        refused(defaults().withProperty(DatabaseTimeoutGuard.DRAIN_TIMEOUT, "60000"));
    }

    @Test
    void idleLimitIsNotCheckedWithoutTheRelay() {
        MockEnvironment query = defaults()
                .withProperty("kafka.enabled", "false")
                .withProperty(DatabaseTimeoutGuard.IDLE_IN_TRANSACTION_TIMEOUT, "1000");

        assertDoesNotThrow(() -> new DatabaseTimeoutGuard(query).afterPropertiesSet());
    }

    /** A lock wait must end as a lock timeout, which is retried, not as a cancelled statement. */
    @Test
    void refusesALockLimitNotBelowTheStatementLimit() {
        IllegalStateException refused = refused(defaults().withProperty(DatabaseTimeoutGuard.LOCK_TIMEOUT, "30000"));

        assertTrue(refused.getMessage().contains(DatabaseTimeoutGuard.LOCK_TIMEOUT), refused.getMessage());
        assertTrue(refused.getMessage().contains(DatabaseTimeoutGuard.STATEMENT_TIMEOUT), refused.getMessage());
    }

    /** 0 switches a limit off; an operator may need that during an incident. */
    @Test
    void aLimitOfZeroIsAllowed() {
        assertDoesNotThrow(() -> new DatabaseTimeoutGuard(
                defaults().withProperty(DatabaseTimeoutGuard.IDLE_IN_TRANSACTION_TIMEOUT, "0")).afterPropertiesSet());
        assertDoesNotThrow(() -> new DatabaseTimeoutGuard(
                defaults().withProperty(DatabaseTimeoutGuard.STATEMENT_TIMEOUT, "0")).afterPropertiesSet());
        assertDoesNotThrow(() -> new DatabaseTimeoutGuard(
                defaults().withProperty(DatabaseTimeoutGuard.LOCK_TIMEOUT, "0")).afterPropertiesSet());
        // Hikari reads 0 as "wait without end"; allowed like the others, with its WARN line.
        assertDoesNotThrow(() -> new DatabaseTimeoutGuard(
                defaults().withProperty(DatabaseTimeoutGuard.CONNECTION_TIMEOUT, "0")).afterPropertiesSet());
    }

    /** The driver takes a URL parameter before the pool's property, so the limits would not apply. */
    @Test
    void refusesOptionsInTheDatabaseUrl() {
        IllegalStateException refused = refused(defaults()
                .withProperty(DatabaseTimeoutGuard.DATASOURCE_URL, "jdbc:postgresql://db:5432/oms?sslmode=require&options=-c%20search_path=oms"));

        assertTrue(refused.getMessage().contains(DatabaseTimeoutGuard.DATASOURCE_URL), refused.getMessage());
        assertTrue(refused.getMessage().contains("options"), refused.getMessage());

        assertDoesNotThrow(() -> new DatabaseTimeoutGuard(defaults()
                .withProperty(DatabaseTimeoutGuard.DATASOURCE_URL, "jdbc:postgresql://db:5432/oms?loggerLevel=OFF")).afterPropertiesSet());

        // Liquibase's own URL, which the migration connection appends its options to.
        IllegalStateException migration = refused(defaults()
                .withProperty(DatabaseTimeoutGuard.MIGRATION_URL, "jdbc:postgresql://ddl:5432/oms?options=-c%20statement_timeout=5000"));
        assertTrue(migration.getMessage().contains(DatabaseTimeoutGuard.MIGRATION_URL), migration.getMessage());
    }

    @Test
    void aNegativeLimitIsRefused() {
        IllegalStateException refused = refused(defaults().withProperty(DatabaseTimeoutGuard.LOCK_TIMEOUT, "-1"));

        assertTrue(refused.getMessage().contains(DatabaseTimeoutGuard.LOCK_TIMEOUT), refused.getMessage());
    }
}
