package org.example.oms.load;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** SPEC-0024 AC-5: the load report states throughput and p50/p95/p99 beside the run configuration. */
class LoadReportWriterTest {

    @Test
    void writesThroughputAndLatencyPercentilesToFile(@TempDir Path directory) throws IOException {
        Map<String, LoadReport.Percentiles> latencies = new LinkedHashMap<>();
        latencies.put("oms_order_time_to_ack", new LoadReport.Percentiles(500, 3.25, 9.5, 24.75));
        latencies.put("oms_order_time_to_market", new LoadReport.Percentiles(0, null, null, null));
        LoadReport report = new LoadReport(
                Instant.parse("2026-11-08T10:15:30Z"),
                "http://localhost:8090",
                500,
                8,
                2,
                Duration.ofSeconds(20),
                2000,
                null,
                latencies,
                Map.of("FILLED", 500L),
                null, null, List.of(), null, Map.of(), Map.of(), List.of());

        Path file = LoadReportWriter.write(report, directory);

        assertEquals("load-baseline-20261108-101530.md", file.getFileName().toString());
        String content = Files.readString(file);
        assertEquals(100.0, report.throughputPerSecond(), 1e-9);
        assertTrue(content.contains("| Throughput (commands/s) | 100.00 |"), content);
        assertTrue(content.contains("| Commands applied | 2000 |"), content);
        assertTrue(content.contains("| Timer | Observations | p50 | p95 | p99 |"), content);
        assertTrue(content.contains("| oms_order_time_to_ack | 500 | 3.25 | 9.50 | 24.75 |"), content);
        assertTrue(content.contains("| oms_order_time_to_market | 0 | n/a | n/a | n/a |"), content);
        assertTrue(content.contains("| Orders | 500 |"), content);
        assertTrue(content.contains("| Concurrency (creates in flight) | 8 |"), content);
        assertTrue(content.contains("| Fill slices per order | 2 |"), content);
        assertTrue(content.contains("| Orders ending FILLED | 500 |"), content);
        assertTrue(content.contains("| WAL bytes written | n/a |"), "no database probe, no figure: " + content);
    }

    /** SPEC-0047 AC-9: the report states the run's write volume, as WAL bytes and per order. */
    @Test
    void writesWalBytesPerOrder(@TempDir Path directory) throws IOException {
        LoadReport report = new LoadReport(
                Instant.parse("2026-11-08T10:15:30Z"),
                "http://localhost:8090",
                500,
                8,
                1,
                Duration.ofSeconds(20),
                1500,
                12_500_000L,
                Map.of(),
                Map.of("FILLED", 500L),
                null, null, List.of(), null, Map.of(), Map.of(), List.of());

        String content = Files.readString(LoadReportWriter.write(report, directory));

        assertEquals(25_000.0, report.walBytesPerOrder(), 1e-9);
        assertTrue(content.contains("| WAL bytes written | 12500000 |"), content);
        assertTrue(content.contains("| WAL bytes per order | 25000.00 |"), content);
    }

    /** SPEC-0101 AC-1: the report states the commit, tree state and images it measured. */
    @Test
    void writesProvenanceSection(@TempDir Path directory) throws IOException {
        String content = Files.readString(LoadReportWriter.write(full("500-run1", List.of()), directory));

        assertTrue(content.contains("## Provenance"), content);
        assertTrue(content.contains("| Commit | " + LoadReportTest.SHA + " |"), content);
        assertTrue(content.contains("| Commit time | 2026-12-08T08:00:00Z |"), content);
        assertTrue(content.contains("| Working tree clean | yes |"), content);
        assertTrue(content.contains("| On origin/main | yes |"), content);
        assertTrue(content.contains("| oms-core image | sha256:aaaa (created 2026-12-08T08:10:00Z) |"), content);
        assertTrue(content.contains("| exchange-simulator image | sha256:bbbb (created 2026-12-08T08:11:00Z) |"), content);
        assertTrue(content.contains("| Host | Windows 11 10.0, 16 processors, docker 28.1.1 |"), content);
        assertTrue(content.contains("Valid baseline run"), content);
    }

    /** SPEC-0101 AC-3: orders not FILLED are counted by state with their reason, and the run is invalid. */
    @Test
    void writesNonFilledByStateWithReason(@TempDir Path directory) throws IOException {
        Map<String, Long> nonFilled = new LinkedHashMap<>();
        nonFilled.put("REFUSED", 2L);
        nonFilled.put("REJ", 1L);
        Map<String, Long> reasons = new LinkedHashMap<>();
        reasons.put("REFUSED: Order exceeds max open exposure", 2L);
        reasons.put("REJ: Venue closed", 1L);
        LoadReport report = new LoadReport(Instant.parse("2026-12-08T10:00:00Z"), "http://localhost:8090", 500, 8, 1,
                Duration.ofSeconds(10), 1491, null, Map.of(), Map.of("FILLED", 497L, "REJ", 1L),
                "500-run2", LoadReportTest.clean(), List.of(), null, nonFilled, reasons,
                List.of("3 of 500 orders not FILLED: {REFUSED=2, REJ=1}"));

        String content = Files.readString(LoadReportWriter.write(report, directory));

        assertTrue(content.contains("**Invalid**"), content);
        assertTrue(content.contains("- 3 of 500 orders not FILLED: {REFUSED=2, REJ=1}"), content);
        assertTrue(content.contains("| REFUSED | 2 |"), content);
        assertTrue(content.contains("| REJ | 1 |"), content);
        assertTrue(content.contains("| REFUSED: Order exceeds max open exposure | 2 |"), content);
        assertTrue(content.contains("| REJ: Venue closed | 1 |"), content);
    }

    /** SPEC-0101 AC-4, AC-5: each hop's rate and backlog with the metric they were read from, and the verdict. */
    @Test
    void writesPerHopSectionWithSources(@TempDir Path directory) throws IOException {
        String content = Files.readString(LoadReportWriter.write(full("500-run1", List.of()), directory));

        assertTrue(content.contains("## Asynchronous leg"), content);
        assertTrue(content.contains("| outbox relay | 1500 | 150.00 | 3 | 0 | Δ oms_outbox_publish_*_count | oms_outbox_pending | - |"), content);
        assertTrue(content.contains("| exchange simulator | 500 | 50.00 | 320 | 0 | Δ simulator_orders_received_total"
                + " | lag of group exchange-simulator on oms_orders | acks+fills 1000 |"), content);
        assertTrue(content.contains("| oms-core command consumer | 1000 | 100.00 | n/a | n/a |"), content);
        assertTrue(content.contains("## Limiting hop (this run)"), content);
        assertTrue(content.contains("**exchange simulator**"), content);
        assertTrue(content.contains("simulator queued"), content);
    }

    @Test
    void marksWarmupDiscarded(@TempDir Path directory) throws IOException {
        String warmup = Files.readString(LoadReportWriter.write(full("500-warmup", List.of()), directory));
        String measured = LoadReportWriter.render(full("500-run1", List.of()));

        assertTrue(warmup.contains("| Run | 500-warmup: warm-up (discarded) |"), warmup);
        assertTrue(measured.contains("| Run | 500-run1 |"), measured);
    }

    /** SPEC-0101 AC-2: a JSON copy of the report beside the Markdown, for the summary and the page. */
    @Test
    void writesJsonSidecarWithSameFigures(@TempDir Path directory) throws IOException {
        LoadReport report = full("500-run1", List.of());

        Path markdown = LoadReportWriter.write(report, directory);

        Path json = directory.resolve("load-baseline-20261208-100000.json");
        assertEquals("load-baseline-20261208-100000.md", markdown.getFileName().toString());
        assertTrue(Files.exists(json));
        assertEquals(report, LoadReportWriter.read(json));
        assertTrue(Files.readString(json).contains("\"gitSha\""), "readable JSON");
    }

    private static LoadReport full(String label, List<String> invalidReasons) {
        Map<String, LoadReport.Percentiles> latencies = new LinkedHashMap<>();
        latencies.put("oms_order_oms_processing_time", new LoadReport.Percentiles(500, 4.5, 12.0, 20.25));
        latencies.put("oms_order_market_round_trip", new LoadReport.Percentiles(500, 900.0, 1800.0, 2100.0));
        List<HopFigures> hops = List.of(
                new HopFigures(HopFigures.Hop.OUTBOX_RELAY, 1500, 150.0, 3L, 0L, "Δ oms_outbox_publish_*_count",
                        "oms_outbox_pending", null),
                new HopFigures(HopFigures.Hop.EXCHANGE_SIMULATOR, 500, 50.0, 320L, 0L, "Δ simulator_orders_received_total",
                        "lag of group exchange-simulator on oms_orders", "acks+fills 1000"),
                new HopFigures(HopFigures.Hop.COMMAND_CONSUMER, 1000, 100.0, null, null, "Δ oms_commands_consumed_total",
                        "lag of group orders-group on commands", null));
        return new LoadReport(Instant.parse("2026-12-08T10:00:00Z"), "http://localhost:8090", 500, 8, 1,
                Duration.ofSeconds(10), 1500, 12_000_000L, latencies, Map.of("FILLED", 500L),
                label, LoadReportTest.clean(), hops,
                new LimitingHopRule.Verdict(HopFigures.Hop.EXCHANGE_SIMULATOR, "exchange simulator: simulator queued"),
                Map.of(), Map.of(), invalidReasons);
    }
}
