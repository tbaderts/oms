package org.omslab.core.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import liquibase.Scope;
import liquibase.command.CommandScope;
import liquibase.resource.ClassLoaderResourceAccessor;

/**
 * SPEC-0182 AC-9, AC-14, AC-15: changelog 036 marks where the existing instruments came from, publishes the
 * table with the columns every replica has, and gives back on rollback what the sync deactivated.
 */
@Tag("integration")
class InstrumentSyncMigrationIntegrationTest {

    static final String TAG_BEFORE = "before-036-instrument-sync";
    private static final String COLUMNS = "select count(*) from information_schema.columns "
            + "where table_name = 'instrument' and column_name in ('listed', 'delisted_at')";
    private static final String PUBLISHED =
            "select count(*) from pg_publication_tables where pubname = 'oms_history' and tablename = 'instrument'";

    @Test
    void primaryKeepsItsRowsAndPublishesThreeColumns() throws Exception {
        MigrationDatabase db = MigrationDatabase.fresh("instrument_sync_primary");
        command(db, "updateToTag", Map.of("tag", TAG_BEFORE, "contexts", "primary"));
        execute(db, "update instrument set active = false where symbol = 'IBM'"); // an operator's decision
        int before = count(db, "select count(*) from instrument");

        command(db, "update", Map.of("contexts", "primary"));

        assertEquals(before, count(db, "select count(*) from instrument"));
        assertEquals(1, count(db, "select count(*) from instrument where not listed"));
        assertEquals(1, count(db, "select count(*) from instrument where symbol = 'BTCUSD' and not listed and active"));
        assertEquals(1, count(db, "select count(*) from instrument where symbol = 'IBM' and listed and not active"));
        assertEquals(0, count(db, "select count(*) from instrument where delisted_at is not null"));
        assertEquals(1, count(db, PUBLISHED + " and attnames::text[] = '{symbol,name,active}'"));

        command(db, "rollback", Map.of("tag", TAG_BEFORE, "contexts", "primary"));
        assertEquals(0, count(db, COLUMNS));
        assertEquals(0, count(db, PUBLISHED));
        assertEquals(before, count(db, "select count(*) from instrument"));
    }

    /** AC-14 */
    @Test
    void onlyListedSymbolsAreMarked() throws Exception {
        MigrationDatabase db = MigrationDatabase.fresh("instrument_sync_own");
        command(db, "updateToTag", Map.of("tag", TAG_BEFORE, "contexts", "primary"));
        execute(db, "insert into instrument (symbol, name) values ('OWN', 'Added by an operator')");

        command(db, "update", Map.of("contexts", "primary"));

        assertEquals(1, count(db, "select count(*) from instrument where symbol = 'OWN' and active and not listed"));
        assertEquals(14_570, count(db, "select count(*) from instrument where listed"));
        assertEquals(0, count(db, "select count(*) from information_schema.tables where table_name like 'instrument_listing%'"));
    }

    /** AC-15 */
    @Test
    void rollbackReactivates() throws Exception {
        MigrationDatabase db = MigrationDatabase.fresh("instrument_sync_rollback");
        command(db, "update", Map.of("contexts", "primary"));
        execute(db, "update instrument set active = false, delisted_at = now() where symbol = 'F'"); // the sync
        execute(db, "update instrument set active = false where symbol = 'IBM'"); // an operator

        command(db, "rollback", Map.of("tag", TAG_BEFORE, "contexts", "primary"));

        assertEquals(1, count(db, "select count(*) from instrument where symbol = 'F' and active"));
        assertEquals(1, count(db, "select count(*) from instrument where symbol = 'IBM' and not active"));
    }

    /** ReplicaSchema empties the copy, and only when the subscription is about to fill it. */
    @Test
    void replicaKeepsItsRowsUntilTheCopy() throws Exception {
        MigrationDatabase db = MigrationDatabase.fresh("instrument_sync_replica");

        command(db, "update", Map.of("contexts", "replica"));

        assertEquals(2, count(db, COLUMNS));
        assertEquals(14_571, count(db, "select count(*) from instrument"));
    }

    /** A Liquibase run without contexts migrates a primary: it must not lose its instruments. */
    @Test
    void runWithoutContextsKeepsTheRows() throws Exception {
        MigrationDatabase db = MigrationDatabase.fresh("instrument_sync_no_context");

        command(db, "update", Map.of());

        assertEquals(14_571, count(db, "select count(*) from instrument"));
        assertEquals(1, count(db, PUBLISHED));
    }

    private static void command(MigrationDatabase db, String name, Map<String, Object> arguments) throws Exception {
        migrate(db.getJdbcUrl(), db.getUsername(), db.getPassword(), name, arguments);
    }

    static void migrate(String url, String user, String password, String name, Map<String, Object> arguments)
            throws Exception {
        Scope.child(
                Map.of(Scope.Attr.resourceAccessor.name(), new ClassLoaderResourceAccessor()),
                () -> {
                    CommandScope command = new CommandScope(name)
                            .addArgumentValue("changelogFile", "db/changelog/db.changelog-master.yaml")
                            .addArgumentValue("url", url)
                            .addArgumentValue("username", user)
                            .addArgumentValue("password", password);
                    arguments.forEach(command::addArgumentValue);
                    command.execute();
                });
    }

    private static void execute(MigrationDatabase db, String sql) throws SQLException {
        try (Connection c = connect(db); Statement s = c.createStatement()) {
            s.execute(sql);
        }
    }

    private static int count(MigrationDatabase db, String sql) throws SQLException {
        try (Connection c = connect(db); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            rs.next();
            return rs.getInt(1);
        }
    }

    private static Connection connect(MigrationDatabase db) throws SQLException {
        return DriverManager.getConnection(db.getJdbcUrl(), db.getUsername(), db.getPassword());
    }
}
