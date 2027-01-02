package org.omslab.core.integration;

import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import liquibase.Scope;
import liquibase.command.CommandScope;
import liquibase.resource.ClassLoaderResourceAccessor;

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

    /**
     * The last tag at which rows of older builds can be migrated: changelog 039 renames columns and
     * refuses a database that holds orders (SPEC-0190). Tests that seed such rows stop here.
     */
    static final String BEFORE_ORDER_VERSION_NAMES = "before-039-order-version-names";

    /** After changelog 039, before an order id became unique (SPEC-0204). */
    static final String BEFORE_ORDER_ID_USED_ONCE = "before-040-order-id-used-once";

    static final String CHANGELOG = "db/changelog/db.changelog-master.yaml";

    /** The changelog without 039, for upgrades that {@code ReplicaSchema} runs: it has no tag to stop at. */
    static final String CHANGELOG_UP_TO_038 = "db/changelog/up-to-038.yaml";

    /** Applies the primary's changelog up to {@code tag}. */
    void migrateTo(String tag) {
        run("updateToTag", tag);
    }

    /** Applies the rest of the primary's changelog, as a start of the service does. */
    void migrateToHead() {
        run("update", null);
    }

    /** Rolls back everything after {@code tag}. */
    void rollBackTo(String tag) {
        run("rollback", tag);
    }

    JdbcTemplate jdbc() {
        return new JdbcTemplate(new DriverManagerDataSource(jdbcUrl, getUsername(), getPassword()));
    }

    private void run(String commandName, String tag) {
        try {
            CommandScope command = new CommandScope(commandName)
                    .addArgumentValue("changelogFile", CHANGELOG)
                    .addArgumentValue("url", jdbcUrl)
                    .addArgumentValue("username", getUsername())
                    .addArgumentValue("password", getPassword())
                    .addArgumentValue("contexts", "primary");
            if (tag != null) {
                command.addArgumentValue("tag", tag);
            }
            Scope.child(Map.of(Scope.Attr.resourceAccessor.name(), new ClassLoaderResourceAccessor()),
                    () -> command.execute());
        } catch (Exception e) {
            throw new IllegalStateException("Could not migrate " + jdbcUrl + (tag == null ? "" : " to " + tag), e);
        }
    }
}
