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
}
