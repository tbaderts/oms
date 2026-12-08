package org.example.oms.integration;

/**
 * A fresh, empty database of a migration test, {@code oms_mig_<name>} in the shared Postgres
 * container (SPEC-0113), instead of a container of its own. It answers the three questions the
 * tests asked their container, so they read as before.
 */
final class MigrationDatabase {

    private final String jdbcUrl;

    private MigrationDatabase(String jdbcUrl) {
        this.jdbcUrl = jdbcUrl;
    }

    /** Database {@code oms_mig_<name>}, created empty once per JVM; the test migrates it itself. */
    static MigrationDatabase fresh(String name) {
        return new MigrationDatabase(AbstractKafkaPostgresIntegrationTest.isolatedDatabaseUrl("mig_" + name));
    }

    String getJdbcUrl() {
        return jdbcUrl;
    }

    String getUsername() {
        return AbstractKafkaPostgresIntegrationTest.postgres.getUsername();
    }

    String getPassword() {
        return AbstractKafkaPostgresIntegrationTest.postgres.getPassword();
    }
}
