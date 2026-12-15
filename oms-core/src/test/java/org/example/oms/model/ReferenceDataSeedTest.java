package org.example.oms.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

/**
 * SPEC-0102 AC-5: the instrument and account seed covers every value the repository's clients send
 * outside CI (smoke and perf scripts, the load suite, the replay harness, mission-control, the order
 * generator notebook, the oms-ui e2e journey), so removing one fails {@code test}.
 */
class ReferenceDataSeedTest {

    static final String INSTRUMENTS = "db/changelog/data/027-instruments.csv";
    static final String ACCOUNTS = "db/changelog/data/027-accounts.csv";

    /** First column → active column, read from a seed CSV with a header row. */
    static Map<String, String> read(String resource) throws IOException {
        InputStream in = ReferenceDataSeedTest.class.getClassLoader().getResourceAsStream(resource);
        assertNotNull(in, resource + " is missing");
        Map<String, String> rows = new LinkedHashMap<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            List<String> lines = reader.lines().filter(line -> !line.isBlank()).toList();
            List<String> header = List.of(lines.get(0).split(","));
            int active = header.indexOf("active");
            for (String line : lines.subList(1, lines.size())) {
                String[] cells = line.split(",", -1);
                assertEquals(header.size(), cells.length, resource + ": " + line);
                assertEquals(null, rows.put(cells[0], cells[active]), resource + ": duplicate " + cells[0]);
            }
        }
        return rows;
    }

    @Test
    void seedCoversScriptsAndClients() throws IOException {
        Map<String, String> instruments = read(INSTRUMENTS);
        Map<String, String> accounts = read(ACCOUNTS);

        List<String> requiredAccounts = new java.util.ArrayList<>(List.of(
                "ACC-SMOKE", "ACC-PERF", "ACC-EXP", "ACC-1", "A1", "load-account", "replay-account",
                "mc-account", "golden-account", "test-account"));
        IntStream.rangeClosed(1, 10).mapToObj(i -> String.format("account-%02d", i)).forEach(requiredAccounts::add);
        for (String account : requiredAccounts) {
            assertTrue(accounts.containsKey(account), "account seed lacks " + account);
        }
        List<String> requiredSymbols = List.of(
                "AAPL", "MSFT", "IBM", "NVDA", "INTC", "ORCL", "BTCUSD",
                // order-generator.ipynb
                "GOOGL", "AMZN", "META", "TSLA", "AMD", "NFLX", "PYPL", "ADBE", "CSCO", "QCOM", "COST", "JPM",
                "V", "JNJ", "WMT", "PG", "MA", "HD", "BAC", "DIS", "KO", "PFE", "XOM", "CVX", "NKE", "MCD");
        for (String symbol : requiredSymbols) {
            assertTrue(instruments.containsKey(symbol), "instrument seed lacks " + symbol);
        }

        // ZZZZ is the tests' unknown symbol; ACC-E2E is not used (the e2e journey uses ACC-SMOKE).
        assertFalse(instruments.containsKey("ZZZZ"));
        assertFalse(accounts.containsKey("ACC-E2E"));
        assertFalse(accounts.containsKey("ACC-NOPE"));

        instruments.forEach((symbol, active) -> assertEquals("true", active, symbol + " is not active"));
        accounts.forEach((account, active) -> assertEquals("true", active, account + " is not active"));
    }

    static final String LISTING = "db/changelog/data/029-instrument-listing.csv";

    /**
     * SPEC-0123 AC-1: the price service's listing, committed verbatim, is a well-formed
     * {@code symbol,name,type,region,currency} file that changelog 029 can load: one row per symbol,
     * five fields each, no symbol with a comma (the query API splits {@code symbols} on commas).
     */
    @Test
    void listingSnapshotIsWellFormed() throws IOException {
        InputStream in = ReferenceDataSeedTest.class.getClassLoader().getResourceAsStream(LISTING);
        assertNotNull(in, LISTING + " is missing");
        List<String> lines;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            lines = reader.lines().filter(line -> !line.isBlank()).toList();
        }
        assertEquals("symbol,name,type,region,currency", lines.get(0));
        java.util.Set<String> symbols = new java.util.HashSet<>();
        for (String line : lines.subList(1, lines.size())) {
            String[] cells = line.split(",", -1);
            assertEquals(5, cells.length, LISTING + ": " + line);
            assertFalse(cells[0].isBlank(), LISTING + ": blank symbol in " + line);
            assertTrue(symbols.add(cells[0]), LISTING + ": duplicate " + cells[0]);
        }
        assertTrue(symbols.size() >= 14_000, "the listing has only " + symbols.size() + " symbols");
        assertTrue(symbols.containsAll(List.of("AAPL", "F")));
        assertFalse(symbols.contains("ZZZZ"), "ZZZZ is the tests' unknown symbol");
        assertFalse(symbols.contains("ZZZI"), "ZZZI is the tests' inactive symbol");
        assertFalse(symbols.contains("ZZZQ"), "ZZZQ is InstrumentQueryIntegrationTest's inactive symbol");
    }

    /** SPEC-0123: changelog 029's rollback keeps exactly the 027 seed's symbols. */
    @Test
    void listingRollbackKeepsTheSeed() throws IOException {
        InputStream in = ReferenceDataSeedTest.class.getClassLoader()
                .getResourceAsStream("db/changelog/029-instrument-listing.yaml");
        assertNotNull(in, "changelog 029 is missing");
        String changelog = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        java.util.regex.Matcher list = java.util.regex.Pattern
                .compile("DELETE FROM instrument WHERE symbol NOT IN \\(([^)]*)\\)").matcher(changelog);
        assertTrue(list.find(), "changelog 029 has no rollback list");
        java.util.Set<String> kept = new java.util.HashSet<>();
        for (String quoted : list.group(1).split(",")) {
            kept.add(quoted.strip().replace("'", ""));
        }
        assertEquals(read(INSTRUMENTS).keySet(), kept);
    }
}
