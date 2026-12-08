package org.example.oms.load;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.example.oms.load.HopFigures.Hop;
import org.junit.jupiter.api.Test;

/** SPEC-0101 AC-2, AC-3, AC-5, AC-6: medians, spreads and the verdict over three measured runs. */
class BaselineSummaryTest {

    @Test
    void mediansOfThreeRuns() {
        BaselineSummary summary = BaselineSummary.of(threeRuns());

        assertEquals(500, summary.orderCount());
        assertEquals(List.of("500-run1", "500-run2", "500-run3"), summary.labels());
        BaselineSummary.Stat throughput = summary.figure(BaselineSummary.THROUGHPUT);
        // 1500 commands in 20 s, 15 s and 10 s: 75, 100, 150 commands/s.
        assertEquals(List.of(75.0, 100.0, 150.0), throughput.values());
        assertEquals(100.0, throughput.median(), 1e-9);
        assertEquals(75.0, throughput.spread(), 1e-9);
        assertEquals(75.0, throughput.spreadPercent(), 1e-9);
        assertEquals(1500.0, summary.figure(BaselineSummary.COMMANDS_APPLIED).median(), 1e-9);
        assertEquals(1.0, summary.figure(BaselineSummary.FILLED_SHARE).median(), 1e-9);
        assertEquals(20.0, summary.figure("oms_order_oms_processing_time p99").median(), 1e-9);
        assertEquals(5.0, summary.figure("oms_order_oms_processing_time p50").median(), 1e-9);
        assertEquals(1900.0, summary.figure("oms_order_market_round_trip p95").median(), 1e-9);
        assertEquals(BaselineSummary.FIGURES.size(), summary.figures().size());
    }

    @Test
    void rejectsOtherThanThreeRunsOrMixedOrderCounts() {
        List<LoadReport> runs = threeRuns();

        assertThrows(IllegalArgumentException.class, () -> BaselineSummary.of(runs.subList(0, 2)));
        assertThrows(IllegalArgumentException.class, () -> BaselineSummary.of(List.of(
                runs.get(0), runs.get(1), runs.get(2), run("500-run4", 10, 20.0, 1L, 100L, 1L))));
        LoadReport other = run("5000-run3", 10, 20.0, 1L, 100L, 1L);
        LoadReport otherCount = new LoadReport(other.startedAt(), other.baseUrl(), 5000, 8, 1, other.duration(),
                other.commandsApplied(), null, other.latencies(), Map.of("FILLED", 5000L), other.label(),
                other.provenance(), other.hops(), other.limitingHop(), Map.of(), Map.of(), List.of());
        assertThrows(IllegalArgumentException.class, () -> BaselineSummary.of(List.of(runs.get(0), runs.get(1), otherCount)));
        assertThrows(IllegalArgumentException.class,
                () -> BaselineSummary.of(List.of(runs.get(0), runs.get(1), runs.get(2).withLabel("500-warmup"))),
                "a warm-up is not a measured run");
    }

    @Test
    void refusesInvalidReport() {
        List<LoadReport> runs = threeRuns();
        LoadReport invalid = LoadReportTest.report(List.of("2 of 500 orders not FILLED: {REJ=2}"));

        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> BaselineSummary.of(List.of(runs.get(0), runs.get(1), invalid)));
        assertTrue(refused.getMessage().contains("not FILLED"), refused.getMessage());
    }

    @Test
    void verdictFromMediansAndPerRunVerdictsListed() {
        BaselineSummary summary = BaselineSummary.of(threeRuns());

        // Simulator peaks 100, 300, 400 → median 300 ≥ 25; consumer peaks 1, 60, 2 → median 2 < 50: the
        // simulator limits, though run 2 on its own blames the consumer.
        assertEquals(Hop.EXCHANGE_SIMULATOR, summary.verdict().hop());
        HopFigures simulator = summary.medianHops().get(1);
        assertEquals(300L, simulator.peakBacklog());
        assertEquals(500L, simulator.processed());
        assertEquals(500 / 15.0, simulator.ratePerSecond(), 1e-9);
        assertEquals(List.of("500-run1: exchange simulator", "500-run2: oms-core command consumer",
                "500-run3: exchange simulator"), summary.perRunVerdicts());
        assertFalse(summary.verdictsAgree());
        String markdown = summary.render();
        assertTrue(markdown.contains("per-run verdicts disagree"), markdown);
        assertTrue(markdown.contains(LimitingHopRule.RULE), markdown);
    }

    @Test
    void comparesWithReferenceInPercent() {
        List<BaselineSummary.Comparison> rows = BaselineSummary.of(threeRuns()).compare();

        BaselineSummary.Comparison throughput = rows.get(0);
        assertEquals(BaselineSummary.REFERENCE_THROUGHPUT, throughput.reference(), 1e-9);
        assertEquals(79.25, throughput.reference(), 1e-9);
        assertEquals(100.0, throughput.median(), 1e-9);
        assertEquals((100.0 - 79.25) / 79.25 * 100, throughput.changePercent(), 1e-9);
        BaselineSummary.Comparison p99 = rows.get(1);
        assertEquals(24.12, p99.reference(), 1e-9);
        assertEquals(20.0, p99.median(), 1e-9);
        assertEquals((20.0 - 24.12) / 24.12 * 100, p99.changePercent(), 1e-9);
    }

    @Test
    void flagsChangeExceedingSpread() {
        List<BaselineSummary.Comparison> rows = BaselineSummary.of(threeRuns()).compare();

        // Throughput: +26.2% against a spread of 75% of the median: within the noise.
        assertFalse(rows.get(0).exceedsSpread());
        // p99 values 19, 20, 21: spread 10% of the median; change -17.1%: beyond the noise.
        assertEquals(10.0, rows.get(1).spreadPercent(), 1e-9);
        assertTrue(rows.get(1).exceedsSpread());
    }

    @Test
    void writesJsonThatReadsBack() {
        BaselineSummary summary = BaselineSummary.of(threeRuns());

        assertEquals(summary, LoadReportWriter.JSON.readValue(LoadReportWriter.JSON.writeValueAsString(summary),
                BaselineSummary.class));
    }

    /** Three valid 500-order runs of 20, 15 and 10 seconds, each 1500 commands. */
    private static List<LoadReport> threeRuns() {
        return List.of(
                run("500-run1", 20, 19.0, 3L, 100L, 1L),
                run("500-run2", 15, 20.0, 2L, 300L, 60L),
                run("500-run3", 10, 21.0, 0L, 400L, 2L));
    }

    private static LoadReport run(String label, int seconds, double p99, long relayPeak, long simulatorPeak, long consumerPeak) {
        Duration duration = Duration.ofSeconds(seconds);
        Map<String, LoadReport.Percentiles> latencies = new LinkedHashMap<>();
        latencies.put("oms_order_time_to_ack", new LoadReport.Percentiles(500, 1.0, 2.0, 3.0));
        latencies.put("oms_order_oms_processing_time", new LoadReport.Percentiles(500, 5.0, 10.0, p99));
        latencies.put("oms_order_market_round_trip", new LoadReport.Percentiles(500, 900.0, 1900.0, 2000.0));
        List<HopFigures> hops = List.of(
                new HopFigures(Hop.OUTBOX_RELAY, 1500, 1500.0 / seconds, relayPeak, 0L, "Δ oms_outbox_publish_*_count", "oms_outbox_pending", null),
                new HopFigures(Hop.EXCHANGE_SIMULATOR, 500, 500.0 / seconds, simulatorPeak, 0L, "Δ simulator_orders_received_total", "lag", null),
                new HopFigures(Hop.COMMAND_CONSUMER, 1000, 1000.0 / seconds, consumerPeak, 0L, "Δ oms_commands_consumed_total", "lag", null));
        return new LoadReport(Instant.parse("2026-12-08T10:00:00Z").plusSeconds(seconds * 100L), "http://localhost:8090",
                500, 8, 1, duration, 1500, null, latencies, Map.of("FILLED", 500L), label, LoadReportTest.clean(), hops,
                LimitingHopRule.decide(hops), Map.of(), Map.of(), List.of());
    }
}
