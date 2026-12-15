package org.example.oms.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import liquibase.Scope;
import liquibase.command.CommandScope;
import liquibase.resource.ClassLoaderResourceAccessor;

/**
 * SPEC-0123 AC-1, AC-2 and AC-8: changelog 029 fills the instrument table once from the price
 * service's listing, keeping the rows of 027, on an empty database and on one migrated before it.
 *
 * <p>No Spring context: Liquibase is run directly against fresh databases in the shared container
 * (SPEC-0113), as a real installation or upgrade would.
 */
@Tag("integration")
class InstrumentListingMigrationIntegrationTest {

    private static final String CHANGELOG = "db/changelog/db.changelog-master.yaml";
    private static final String SEED = "db/changelog/data/027-instruments.csv";
    private static final String LISTING = "db/changelog/data/029-instrument-listing.csv";
    private static final String TAG_BEFORE = "before-029-instrument-listing";

    /** AC-1 */
    @Test
    void emptyDatabaseGetsEveryListedInstrument() throws Exception {
        MigrationDatabase db = MigrationDatabase.fresh("instrument_listing_empty");
        update(db);
        assertListingState(db);
    }

    /** AC-8 */
    @Test
    void listingChangesetTakesUnder15Seconds() throws Exception {
        MigrationDatabase db = MigrationDatabase.fresh("instrument_listing_timing");
        update(db);
        try (Connection c = connect(db); Statement s = c.createStatement();
                ResultSet rs = s.executeQuery(
                        "select id, dateexecuted from databasechangelog where id in "
                                + "('029-tag-before-instrument-listing', '029-instrument-listing')")) {
            Map<String, Timestamp> at = new HashMap<>();
            while (rs.next()) {
                at.put(rs.getString(1), rs.getTimestamp(2));
            }
            Duration took = Duration.between(
                    at.get("029-tag-before-instrument-listing").toInstant(),
                    at.get("029-instrument-listing").toInstant());
            assertTrue(took.compareTo(Duration.ofSeconds(15)) < 0, "changelog 029 took " + took);
        }
    }

    /** AC-2 */
    @Test
    void upgradeFrom027AddsTheListingWithoutConflict() throws Exception {
        MigrationDatabase db = MigrationDatabase.fresh("instrument_listing_upgrade");
        command("updateToTag", db, Map.of("tag", TAG_BEFORE));
        assertEquals(read(SEED).size(), count(db, "select count(*) from instrument"), "027 state before 029");

        update(db);
        assertListingState(db);

        int changesets = count(db, "select count(*) from databasechangelog");
        int instruments = count(db, "select count(*) from instrument");
        update(db);
        assertEquals(changesets, count(db, "select count(*) from databasechangelog"), "a second update runs nothing");
        assertEquals(instruments, count(db, "select count(*) from instrument"));
    }

    /** Every listed and every seeded symbol, all active, and the seed's names kept. */
    private static void assertListingState(MigrationDatabase db) throws Exception {
        Map<String, String> seed = read(SEED);
        Map<String, String> listing = read(LISTING);
        java.util.Set<String> expected = new java.util.HashSet<>(listing.keySet());
        expected.addAll(seed.keySet());

        Map<String, String> names = new HashMap<>();
        try (Connection c = connect(db); Statement s = c.createStatement();
                ResultSet rs = s.executeQuery("select symbol, name, active from instrument")) {
            while (rs.next()) {
                assertTrue(rs.getBoolean(3), rs.getString(1) + " is not active");
                names.put(rs.getString(1), rs.getString(2));
            }
        }
        assertEquals(expected, names.keySet());
        seed.forEach((symbol, name) -> assertEquals(name, names.get(symbol), "027 name of " + symbol));
        for (String symbol : List.of("F", "CAPTW(EXP20260807)", "NYCB- PR-U")) {
            assertEquals(listing.get(symbol), names.get(symbol), symbol);
        }
        assertEquals(0, count(db, "select count(*) from information_schema.tables where table_name = 'instrument_listing_import'"),
                "the staging table is dropped");
    }

    /** First column → second column (symbol → name) of a CSV with a header row. */
    private static Map<String, String> read(String resource) throws IOException {
        InputStream in = InstrumentListingMigrationIntegrationTest.class.getClassLoader().getResourceAsStream(resource);
        Map<String, String> rows = new LinkedHashMap<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            reader.lines().skip(1).filter(line -> !line.isBlank()).forEach(line -> {
                String[] cells = line.split(",", -1);
                rows.put(cells[0], cells[1]);
            });
        }
        return rows;
    }

    private static void update(MigrationDatabase db) throws Exception {
        command("update", db, Map.of());
    }

    private static void command(String name, MigrationDatabase db, Map<String, Object> arguments) throws Exception {
        Scope.child(
                Map.of(Scope.Attr.resourceAccessor.name(), new ClassLoaderResourceAccessor()),
                () -> {
                    CommandScope command = new CommandScope(name)
                            .addArgumentValue("changelogFile", CHANGELOG)
                            .addArgumentValue("url", db.getJdbcUrl())
                            .addArgumentValue("username", db.getUsername())
                            .addArgumentValue("password", db.getPassword());
                    arguments.forEach(command::addArgumentValue);
                    command.execute();
                });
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
