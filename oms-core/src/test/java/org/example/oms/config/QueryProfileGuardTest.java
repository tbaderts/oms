package org.example.oms.config;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.env.MockEnvironment;

/**
 * SPEC-0021: a query instance refuses to start with a setting that would make it consume, migrate,
 * archive, run end of day or write, for instance an environment variable outranking
 * application-query.yml.
 */
class QueryProfileGuardTest {

    /** The settings application-query.yml gives the query profile. */
    private static MockEnvironment queryProfile() {
        return new MockEnvironment()
                .withProperty("kafka.enabled", "false")
                .withProperty("spring.liquibase.enabled", "false")
                .withProperty("oms.replica.enabled", "false")
                .withProperty("oms.end-of-day.enabled", "false")
                .withProperty("spring.datasource.hikari.read-only", "true")
                .withProperty("spring.datasource.hikari.connection-init-sql",
                        "SET SESSION CHARACTERISTICS AS TRANSACTION READ ONLY");
    }

    @Test
    void passesForTheProfilesValues() {
        assertEquals(List.of(), QueryProfileGuard.violations(queryProfile()));
        assertDoesNotThrow(() -> new QueryProfileGuard(queryProfile()).afterPropertiesSet());
    }

    @ParameterizedTest
    @CsvSource({
        "kafka.enabled, true",
        "spring.liquibase.enabled, true",
        "oms.replica.enabled, true",
        "oms.end-of-day.enabled, true",
        "spring.datasource.hikari.read-only, false"
    })
    void refusesContradictorySettings(String name, String value) {
        MockEnvironment environment = queryProfile().withProperty(name, value);

        IllegalStateException refused =
                assertThrows(IllegalStateException.class, () -> new QueryProfileGuard(environment).afterPropertiesSet());

        assertTrue(refused.getMessage().contains(name + "=" + value), refused::getMessage);
    }

    /**
     * The session setting is what makes autocommit writes fail (pgjdbc applies readOnly to transactions
     * only), so overriding it is refused too.
     */
    @Test
    void refusesASessionThatIsNotReadOnly() {
        for (String initSql : new String[] {"", "SELECT 1", "SET search_path TO public"}) {
            MockEnvironment environment =
                    queryProfile().withProperty("spring.datasource.hikari.connection-init-sql", initSql);

            List<String> violations = QueryProfileGuard.violations(environment);

            assertEquals(1, violations.size(), () -> initSql + ": " + violations);
            assertTrue(violations.get(0).startsWith("spring.datasource.hikari.connection-init-sql"), violations::toString);
        }
    }

    /**
     * Spring's own defaults (Liquibase on, end of day on, read-write pool, no session setting) are
     * refused when not overridden.
     */
    @Test
    void refusesDefaultsThatAreNotOverridden() {
        List<String> violations = QueryProfileGuard.violations(new MockEnvironment());

        assertEquals(4, violations.size(), violations::toString);
    }
}
