package org.example.oms.profile;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.ToDoubleFunction;

/**
 * Where a create spends its time, over many traces (SPEC-0116 AC-2, AC-3).
 *
 * <p>Spans are keyed by path: the span names from the entry span down, joined by {@value #SEPARATOR}.
 * A span of a service other than oms-core carries its service in brackets. Several spans with the same
 * path in one trace are summed for that trace. A path's statistics are over the traces it appears in.
 *
 * <p>Self time (design D4) is a span's duration minus the union of its direct children's intervals,
 * each child clipped to the span first; the clipped interval is what the child passes down. So when
 * siblings do not overlap, a create's self times add up to its entry span's duration exactly.
 * What the relay publishes for a create, and what consumers do with it, is below the create's spans since
 * SPEC-0148 but not part of the request: it is left out. Unattributed time is the entry span's own self time. Percentiles are nearest rank (D5).
 *
 * @param traceCount creates profiled
 * @param skipped traces given that were not a create (no create entry span)
 * @param entryMedianMillis median duration of the entry span
 * @param entryP99Millis p99 duration of the entry span
 * @param entryMeanMillis mean duration of the entry span
 * @param unattributedMedianMillis median self time of the entry span
 * @param unattributedP99Millis p99 self time of the entry span
 * @param paths every span path, in first-seen order
 * @param processorGaps the time inside {@code secured request} before and after the processor span
 */
public record CreatePathProfile(
        int traceCount,
        int skipped,
        double entryMedianMillis,
        double entryP99Millis,
        double entryMeanMillis,
        double unattributedMedianMillis,
        double unattributedP99Millis,
        List<PathStats> paths,
        ProcessorGaps processorGaps) {

    static final String SECURED_REQUEST = "secured request";
    static final String PROCESSOR = "OrderCreateCommandProcessor#process";

    /**
     * Where the self time of {@code secured request} falls: before the processor span starts (request
     * intake, binding and the controller up to the dispatch) or after it ends (dispatch commit, command
     * log, response), per create, in ms.
     *
     * @param traces creates that have both spans
     * @param beforeMedianMillis median time from the start of {@code secured request} to the processor start
     * @param beforeP99Millis p99 of that time
     * @param afterMedianMillis median time from the processor end to the end of {@code secured request}
     * @param afterP99Millis p99 of that time
     */
    public record ProcessorGaps(int traces, double beforeMedianMillis, double beforeP99Millis,
            double afterMedianMillis, double afterP99Millis) {}

    /**
     * The traces whose create entry span starts within [from, to], both inclusive, so a profile holds
     * only the creates of its own run; traces that are not a create are dropped.
     */
    public static List<SpanTree> startingWithin(List<SpanTree> traces, Instant from, Instant to) {
        long fromNanos = from.getEpochSecond() * 1_000_000_000L + from.getNano();
        long toNanos = to.getEpochSecond() * 1_000_000_000L + to.getNano();
        return traces.stream()
                .filter(t -> t.createEntry().map(e -> e.startNanos() >= fromNanos && e.startNanos() <= toNanos).orElse(false))
                .toList();
    }

    /** Fewest creates a profile is made from (AC-2). */
    public static final int MIN_TRACES = 100;
    public static final String SEPARATOR = " > ";

    /**
     * One span path's figures.
     *
     * @param path the span path
     * @param traces creates the path appears in
     * @param medianMillis median duration, over those creates
     * @param p99Millis p99 duration
     * @param medianSelfMillis median self time
     * @param p99SelfMillis p99 self time
     * @param meanSelfPerCreateMillis self time summed over all creates, divided by all creates
     *     (absent counts as 0), so that these means add up to the mean entry duration
     */
    public record PathStats(String path, int traces, double medianMillis, double p99Millis,
            double medianSelfMillis, double p99SelfMillis, double meanSelfPerCreateMillis) {}

    /** Profiles the creates among the traces; refuses fewer than {@link #MIN_TRACES}. */
    public static CreatePathProfile of(List<SpanTree> traces) {
        List<SpanTree.Span> entries = new ArrayList<>();
        traces.forEach(t -> t.createEntry().ifPresent(entries::add));
        if (entries.size() < MIN_TRACES) {
            throw new IllegalArgumentException("Only " + entries.size() + " create traces of " + traces.size()
                    + "; a profile needs at least " + MIN_TRACES);
        }
        Map<String, List<Double>> durations = new LinkedHashMap<>();
        Map<String, List<Double>> selves = new LinkedHashMap<>();
        List<Double> entryDurations = new ArrayList<>();
        List<Double> unattributed = new ArrayList<>();
        List<Double> before = new ArrayList<>();
        List<Double> after = new ArrayList<>();
        for (SpanTree.Span entry : entries) {
            entry.children().stream().filter(c -> c.name().equals(SECURED_REQUEST)).findFirst().ifPresent(secured ->
                    secured.children().stream().filter(c -> c.name().equals(PROCESSOR)).findFirst().ifPresent(processor -> {
                        before.add((processor.startNanos() - secured.startNanos()) / 1e6);
                        after.add((secured.endNanos() - processor.endNanos()) / 1e6);
                    }));
            entryDurations.add(entry.durationNanos() / 1e6);
            Map<String, Long> duration = new LinkedHashMap<>();
            durationsByPath(entry, entry.name(), duration);
            Map<String, Long> self = selfTimes(entry);
            duration.forEach((path, nanos) -> durations.computeIfAbsent(path, p -> new ArrayList<>()).add(nanos / 1e6));
            self.forEach((path, nanos) -> selves.computeIfAbsent(path, p -> new ArrayList<>()).add(nanos / 1e6));
            unattributed.add(self.get(entry.name()) / 1e6);
        }
        List<PathStats> paths = new ArrayList<>();
        durations.forEach((path, values) -> {
            List<Double> self = selves.get(path);
            paths.add(new PathStats(path, values.size(), nearestRank(values, 0.5), nearestRank(values, 0.99),
                    nearestRank(self, 0.5), nearestRank(self, 0.99), sum(self) / entries.size()));
        });
        return new CreatePathProfile(entries.size(), traces.size() - entries.size(),
                nearestRank(entryDurations, 0.5), nearestRank(entryDurations, 0.99), sum(entryDurations) / entries.size(),
                nearestRank(unattributed, 0.5), nearestRank(unattributed, 0.99), List.copyOf(paths),
                new ProcessorGaps(before.size(), nearestRank(before, 0.5), nearestRank(before, 0.99),
                        nearestRank(after, 0.5), nearestRank(after, 0.99)));
    }

    /**
     * The AC-3 verdict: the shortest prefix of the paths ranked by self time, descending, whose summed
     * self times reach at least half the entry span's duration. The entry span's own self time (the
     * unattributed time) competes as a path. Basis {@link #MEDIAN} uses medians; when even every path
     * together falls short, basis {@link #MEAN} uses the per-create means, which are additive.
     *
     * @param basis {@link #MEDIAN} or {@link #MEAN}
     * @param paths the named paths, largest first
     * @param coveredMillis their summed self time
     * @param entryMillis the entry span duration on the same basis
     * @param reachedHalf true when coveredMillis is at least half of entryMillis
     */
    public record Verdict(String basis, List<String> paths, double coveredMillis, double entryMillis, boolean reachedHalf) {}

    /**
     * One named path from concurrency 1 to 8.
     *
     * @param ratio c8 over c1; null when c1 is 0
     * @param trend {@link #GROWS} or {@link #FLAT}
     */
    public record Growth(String path, double c1Millis, double c8Millis, Double ratio, double deltaMillis, String trend) {}

    /** The paths the concurrency-8 verdict names, compared with concurrency 1 on the verdict's basis. */
    public record Comparison(String basis, Verdict c8Verdict, List<Growth> rows) {}

    public static final String MEDIAN = "median";
    public static final String MEAN = "mean";
    public static final String GROWS = "grows";
    public static final String FLAT = "flat";

    /** The AC-3 verdict over this profile. */
    public Verdict verdict() {
        Verdict byMedian = verdict(MEDIAN, PathStats::medianSelfMillis, entryMedianMillis);
        return byMedian.reachedHalf() ? byMedian : verdict(MEAN, PathStats::meanSelfPerCreateMillis, entryMeanMillis);
    }

    private Verdict verdict(String basis, ToDoubleFunction<PathStats> self, double entry) {
        List<PathStats> ranked = new ArrayList<>(paths);
        ranked.sort(Comparator.comparingDouble(self).reversed());
        List<String> named = new ArrayList<>();
        double covered = 0;
        for (PathStats path : ranked) {
            if (covered >= entry / 2) {
                break;
            }
            named.add(path.path());
            covered += self.applyAsDouble(path);
        }
        boolean reached = covered >= entry / 2;
        return new Verdict(basis, reached ? List.copyOf(named) : List.of(), covered, entry, reached);
    }

    /** Growth of the paths the concurrency-8 verdict names, from concurrency 1 to 8. */
    public static Comparison compare(CreatePathProfile c1, CreatePathProfile c8) {
        Verdict verdict = c8.verdict();
        ToDoubleFunction<PathStats> self =
                MEAN.equals(verdict.basis()) ? PathStats::meanSelfPerCreateMillis : PathStats::medianSelfMillis;
        List<Growth> rows = new ArrayList<>();
        for (String path : verdict.paths()) {
            double at8 = c8.path(path).map(self::applyAsDouble).orElse(0.0);
            double at1 = c1.path(path).map(self::applyAsDouble).orElse(0.0);
            rows.add(new Growth(path, at1, at8, at1 > 0 ? at8 / at1 : null, at8 - at1, trend(at1, at8)));
        }
        return new Comparison(verdict.basis(), verdict, List.copyOf(rows));
    }

    /** {@link #GROWS} when c8 is at least twice c1 and at least 1 ms more; otherwise {@link #FLAT}. */
    static String trend(double c1Millis, double c8Millis) {
        return c8Millis >= 2 * c1Millis && c8Millis - c1Millis >= 1.0 ? GROWS : FLAT;
    }

    /** The figures of one path. */
    public Optional<PathStats> path(String path) {
        return paths.stream().filter(p -> p.path().equals(path)).findFirst();
    }

    /** Self time per span path below and including the entry span, in nanoseconds, summed per path. */
    public static Map<String, Long> selfTimes(SpanTree.Span entry) {
        Map<String, Long> self = new LinkedHashMap<>();
        selfTimes(entry, entry.name(), entry.startNanos(), entry.endNanos(), self);
        return self;
    }

    private static void selfTimes(SpanTree.Span span, String path, long start, long end, Map<String, Long> out) {
        long cover = 0;
        long coveredTo = start;
        List<SpanTree.Span> children = new ArrayList<>(ofTheRequest(span));
        children.sort(Comparator.comparingLong(SpanTree.Span::startNanos));
        for (SpanTree.Span child : children) {
            long childStart = Math.max(start, Math.min(end, child.startNanos()));
            long childEnd = Math.max(childStart, Math.min(end, child.endNanos()));
            long from = Math.max(coveredTo, childStart);
            if (childEnd > from) {
                cover += childEnd - from;
                coveredTo = childEnd;
            }
            selfTimes(child, path + SEPARATOR + label(child), childStart, childEnd, out);
        }
        out.merge(path, (end - start) - cover, Long::sum);
    }

    private static void durationsByPath(SpanTree.Span span, String path, Map<String, Long> out) {
        out.merge(path, span.durationNanos(), Long::sum);
        ofTheRequest(span).forEach(child -> durationsByPath(child, path + SEPARATOR + label(child), out));
    }

    private static List<SpanTree.Span> ofTheRequest(SpanTree.Span span) {
        return span.children().stream().filter(child -> !child.name().startsWith("outbox publish ")).toList();
    }

    /** A span's name, with its service in brackets when that is not oms-core. */
    static String label(SpanTree.Span span) {
        return span.service() == null || SpanTree.SERVICE.equals(span.service())
                ? span.name()
                : span.name() + " [" + span.service() + "]";
    }

    /** The ceil(q × n)-th smallest value (nearest rank); 0 for no values. */
    static double nearestRank(List<Double> values, double q) {
        if (values.isEmpty()) {
            return 0;
        }
        List<Double> sorted = values.stream().sorted().toList();
        int rank = (int) Math.ceil(q * sorted.size());
        return sorted.get(Math.max(0, Math.min(sorted.size(), rank) - 1));
    }

    private static double sum(List<Double> values) {
        return values.stream().mapToDouble(Double::doubleValue).sum();
    }
}
