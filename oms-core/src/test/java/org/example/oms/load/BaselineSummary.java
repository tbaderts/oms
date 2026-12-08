package org.example.oms.load;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * The three measured runs of one order count, summarised (SPEC-0101 AC-2, AC-5, AC-6): the median and
 * spread of each figure, the median per-hop figures, the limiting-hop verdict on those medians with
 * each run's own verdict beside it, and the comparison with the 2026-11-08 baseline.
 *
 * <p>Refuses (IllegalArgumentException) anything but exactly three valid, measured (not warm-up)
 * runs of one order count: an invalid run is replaced by a rerun, never counted (AC-3).
 *
 * @param orderCount orders per run
 * @param labels the runs' labels, in the order given
 * @param figures per figure name (see {@link #FIGURES}), its values, median and spread
 * @param medianHops per hop, upstream to downstream, the median of each figure over the runs
 * @param medianFilled the median of orders FILLED
 * @param medianDuration the median run duration
 * @param verdict the limiting-hop rule applied to the median hop figures
 * @param perRunVerdicts each run's own verdict, {@code "<label>: <hop or none>"}
 */
public record BaselineSummary(
        int orderCount,
        List<String> labels,
        Map<String, Stat> figures,
        List<HopFigures> medianHops,
        long medianFilled,
        Duration medianDuration,
        LimitingHopRule.Verdict verdict,
        List<String> perRunVerdicts) {

    /**
     * The 2026-11-08 baseline (oms-knowledge-base/architecture/assessments/load-baseline-2026-11-08.md,
     * 500 orders): throughput 79.25 commands/s and {@code oms_order_oms_processing_time} p99 24.12 ms.
     */
    public static final double REFERENCE_THROUGHPUT = 79.25;
    public static final double REFERENCE_OMS_PROCESSING_P99 = 24.12;

    public static final String THROUGHPUT = "throughput (commands/s)";
    public static final String COMMANDS_APPLIED = "commands applied";
    public static final String FILLED_SHARE = "FILLED / submitted";
    static final List<String> TIMERS = List.of("oms_order_oms_processing_time", "oms_order_market_round_trip");
    static final List<String> FIGURES;

    static {
        List<String> names = new ArrayList<>(List.of(THROUGHPUT, COMMANDS_APPLIED, FILLED_SHARE));
        for (String timer : TIMERS) {
            for (String p : List.of("p50", "p95", "p99")) {
                names.add(timer + " " + p);
            }
        }
        FIGURES = List.copyOf(names);
    }

    /**
     * One figure over the runs.
     *
     * @param values per run, in order; null where a run has none
     * @param median the median of the non-null values; null when none
     * @param spread max - min of the non-null values
     * @param spreadPercent the spread as a percentage of the median
     */
    public record Stat(List<Double> values, Double median, Double spread, Double spreadPercent) {

        static Stat of(List<Double> values) {
            List<Double> present = values.stream().filter(Objects::nonNull).sorted().toList();
            if (present.isEmpty()) {
                return new Stat(values, null, null, null);
            }
            double median = BaselineSummary.median(present);
            double spread = present.getLast() - present.getFirst();
            return new Stat(values, median, spread, median == 0 ? null : spread / median * 100);
        }
    }

    /** A row of the comparison with the 2026-11-08 baseline (AC-6). */
    public record Comparison(String figure, double reference, double median, double changePercent,
            double spreadPercent, boolean exceedsSpread) {}

    public static BaselineSummary of(List<LoadReport> runs) {
        if (runs.size() != 3) {
            throw new IllegalArgumentException("A baseline needs exactly three measured runs, got " + runs.size());
        }
        int orderCount = runs.getFirst().orderCount();
        for (LoadReport run : runs) {
            if (run.orderCount() != orderCount) {
                throw new IllegalArgumentException("Runs of different order counts: " + orderCount + " and " + run.orderCount());
            }
            if (run.warmup()) {
                throw new IllegalArgumentException(run.label() + " is a warm-up run, which is discarded");
            }
            if (!run.valid()) {
                throw new IllegalArgumentException(run.label() + " is not a valid run and must be replaced: " + run.invalidReasons());
            }
        }
        Map<String, Stat> figures = new LinkedHashMap<>();
        figures.put(THROUGHPUT, stat(runs, LoadReport::throughputPerSecond));
        figures.put(COMMANDS_APPLIED, stat(runs, r -> (double) r.commandsApplied()));
        figures.put(FILLED_SHARE, stat(runs, r -> r.orderCount() == 0 ? null : (double) r.filled() / r.orderCount()));
        for (String timer : TIMERS) {
            figures.put(timer + " p50", stat(runs, r -> percentiles(r, timer) == null ? null : percentiles(r, timer).p50Millis()));
            figures.put(timer + " p95", stat(runs, r -> percentiles(r, timer) == null ? null : percentiles(r, timer).p95Millis()));
            figures.put(timer + " p99", stat(runs, r -> percentiles(r, timer) == null ? null : percentiles(r, timer).p99Millis()));
        }
        List<HopFigures> medianHops = new ArrayList<>();
        for (int i = 0; i < runs.getFirst().hops().size(); i++) {
            int index = i;
            List<HopFigures> perRun = runs.stream().map(r -> r.hops().get(index)).toList();
            HopFigures first = perRun.getFirst();
            medianHops.add(new HopFigures(first.hop(),
                    Math.round(median(perRun.stream().map(h -> (double) h.processed()).toList())),
                    median(perRun.stream().map(HopFigures::ratePerSecond).toList()),
                    medianLong(perRun.stream().map(HopFigures::peakBacklog).toList()),
                    medianLong(perRun.stream().map(HopFigures::endBacklog).toList()),
                    first.rateSource(), first.backlogSource(), "median of " + runs.size() + " runs"));
        }
        long medianFilled = Math.round(median(runs.stream().map(r -> (double) r.filled()).toList()));
        Duration medianDuration = Duration.ofNanos(Math.round(median(runs.stream().map(r -> (double) r.duration().toNanos()).toList())));
        List<String> perRunVerdicts = runs.stream().map(r -> {
            LimitingHopRule.Verdict v = r.limitingHop() != null ? r.limitingHop() : LimitingHopRule.decide(r.hops());
            return r.label() + ": " + (v.hop() == null ? "none" : v.hop().label());
        }).toList();
        return new BaselineSummary(orderCount, runs.stream().map(LoadReport::label).toList(), figures, medianHops,
                medianFilled, medianDuration, LimitingHopRule.decide(medianHops), perRunVerdicts);
    }

    public Stat figure(String name) {
        Stat stat = figures.get(name);
        if (stat == null) {
            throw new IllegalArgumentException("No figure " + name);
        }
        return stat;
    }

    /** True when every run's own verdict names the same hop. */
    public boolean verdictsAgree() {
        return perRunVerdicts.stream().map(v -> v.substring(v.indexOf(": ") + 2)).distinct().count() == 1;
    }

    /** Throughput and OMS-processing p99 against the 2026-11-08 baseline (AC-6). */
    public List<Comparison> compare() {
        return List.of(
                comparison(THROUGHPUT, REFERENCE_THROUGHPUT, figure(THROUGHPUT)),
                comparison("oms_order_oms_processing_time p99 (ms)", REFERENCE_OMS_PROCESSING_P99,
                        figure("oms_order_oms_processing_time p99")));
    }

    private static Comparison comparison(String name, double reference, Stat stat) {
        double median = stat.median() == null ? Double.NaN : stat.median();
        double change = (median - reference) / reference * 100;
        double spread = stat.spreadPercent() == null ? Double.NaN : stat.spreadPercent();
        return new Comparison(name, reference, median, change, spread, Math.abs(change) > spread);
    }

    /** The summary as Markdown, whose tables go onto the assessment page. */
    public String render() {
        StringBuilder md = new StringBuilder();
        md.append("# Load baseline summary — ").append(orderCount).append(" orders\n\n");
        md.append("Measured runs: ").append(String.join(", ", labels)).append(".\n\n");
        md.append("## Figures\n\n| Figure |");
        labels.forEach(l -> md.append(' ').append(l).append(" |"));
        md.append(" Median | Spread | Spread % |\n|---|");
        labels.forEach(l -> md.append("---|"));
        md.append("---|---|---|\n");
        figures.forEach((name, stat) -> {
            md.append("| ").append(name).append(" |");
            stat.values().forEach(v -> md.append(' ').append(format(v)).append(" |"));
            md.append(' ').append(format(stat.median())).append(" | ").append(format(stat.spread()))
                    .append(" | ").append(format(stat.spreadPercent())).append(" |\n");
        });
        md.append("\n## Asynchronous leg (medians)\n\n");
        md.append("| Hop | Processed | Rate (msg/s) | Peak backlog | End backlog | Rate source | Backlog source |\n")
                .append("|---|---|---|---|---|---|---|\n");
        for (HopFigures hop : medianHops) {
            md.append("| ").append(hop.hop().label()).append(" | ").append(hop.processed()).append(" | ")
                    .append(format(hop.ratePerSecond())).append(" | ").append(text(hop.peakBacklog())).append(" | ")
                    .append(text(hop.endBacklog())).append(" | ").append(hop.rateSource()).append(" | ")
                    .append(hop.backlogSource()).append(" |\n");
        }
        md.append("\n## Limiting hop\n\n");
        md.append("Rule: ").append(LimitingHopRule.RULE).append(".\n\n");
        md.append("Verdict on the medians: **").append(verdict.hop() == null ? "none" : verdict.hop().label())
                .append("**. ").append(verdict.reasoning()).append("\n\n");
        md.append("Per-run verdicts").append(verdictsAgree() ? " (agree)" : " (the per-run verdicts disagree; the median verdict stands)")
                .append(":\n\n");
        perRunVerdicts.forEach(v -> md.append("- ").append(v).append('\n'));
        md.append("\n## Comparison with 2026-11-08\n\n");
        md.append("| Figure | 2026-11-08 | Median now | Change % | Spread % of the runs | Change exceeds spread |\n")
                .append("|---|---|---|---|---|---|\n");
        for (Comparison c : compare()) {
            md.append("| ").append(c.figure()).append(" | ").append(format(c.reference())).append(" | ")
                    .append(format(c.median())).append(" | ").append(String.format(Locale.ROOT, "%+.1f", c.changePercent()))
                    .append(" | ").append(format(c.spreadPercent())).append(" | ").append(c.exceedsSpread() ? "yes" : "no")
                    .append(" |\n");
        }
        return md.toString();
    }

    private static LoadReport.Percentiles percentiles(LoadReport run, String timer) {
        return run.latencies().get(timer);
    }

    private static Stat stat(List<LoadReport> runs, Function<LoadReport, Double> figure) {
        List<Double> values = new ArrayList<>();
        runs.forEach(r -> values.add(figure.apply(r)));
        return Stat.of(values);
    }

    private static Long medianLong(List<Long> values) {
        List<Double> present = values.stream().filter(Objects::nonNull).map(Long::doubleValue).toList();
        return present.isEmpty() ? null : Math.round(median(present));
    }

    static double median(List<Double> values) {
        List<Double> sorted = values.stream().sorted().toList();
        int n = sorted.size();
        return n % 2 == 1 ? sorted.get(n / 2) : (sorted.get(n / 2 - 1) + sorted.get(n / 2)) / 2;
    }

    private static String format(Double value) {
        return value == null || value.isNaN() ? "n/a" : String.format(Locale.ROOT, "%.2f", value);
    }

    private static String text(Object value) {
        return value == null ? "n/a" : value.toString();
    }
}
