package org.example.oms.load;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * One load-suite run (SPEC-0024): its configuration and what it measured.
 *
 * @param startedAt when the first order was submitted
 * @param baseUrl the oms-core under test
 * @param orderCount orders submitted
 * @param concurrency creates in flight at once
 * @param fillSlices fills per order the simulator was configured for
 * @param duration first submit until the last order was terminal
 * @param commandsApplied commands applied by oms-core during the run: the creates plus the accepts
 *     and fills consumed from Kafka
 * @param walBytes PostgreSQL WAL bytes written during the run, the database's write volume
 *     (SPEC-0047); null when the suite could not reach the database
 * @param latencies per SLA timer name, its percentiles over this run
 * @param finalStates per terminal state, how many orders ended in it
 * @param label the run's label ({@code OMS_LOAD_RUN_LABEL}, e.g. {@code 500-run1}); a label ending in
 *     {@code warmup} marks a discarded warm-up run (SPEC-0101); may be null
 * @param provenance the commit and images measured (SPEC-0101 AC-1); null when not captured
 * @param hops the asynchronous leg's hops, upstream to downstream (SPEC-0101 AC-4)
 * @param limitingHop this run's verdict on the limiting hop (SPEC-0101 AC-5); null when not decided
 * @param nonFilled per outcome other than FILLED, how many orders had it: terminal states, refused
 *     creates as {@code REFUSED}, orders still open at the timeout as {@code NOT_TERMINAL} (AC-3)
 * @param nonFilledReasons per {@code "<state>: <reason>"}, how many orders (AC-3)
 * @param invalidReasons why this run is not a valid baseline; empty when it is
 */
public record LoadReport(
        Instant startedAt,
        String baseUrl,
        int orderCount,
        int concurrency,
        int fillSlices,
        Duration duration,
        long commandsApplied,
        Long walBytes,
        Map<String, Percentiles> latencies,
        Map<String, Long> finalStates,
        String label,
        Provenance provenance,
        List<HopFigures> hops,
        LimitingHopRule.Verdict limitingHop,
        Map<String, Long> nonFilled,
        Map<String, Long> nonFilledReasons,
        List<String> invalidReasons) {

    /** Outcome of an order whose create was refused (not 201). */
    public static final String REFUSED = "REFUSED";
    /** Outcome of an order still not terminal when the run timed out. */
    public static final String NOT_TERMINAL = "NOT_TERMINAL";

    /** Commands applied per second of wall time. */
    public double throughputPerSecond() {
        double seconds = duration.toNanos() / 1e9;
        return seconds <= 0 ? 0 : commandsApplied / seconds;
    }

    /** WAL bytes written per order submitted; null without a WAL figure. */
    public Double walBytesPerOrder() {
        return walBytes == null || orderCount <= 0 ? null : (double) walBytes / orderCount;
    }

    /** Orders that ended FILLED. */
    public long filled() {
        return finalStates.getOrDefault("FILLED", 0L);
    }

    /** True when the run is a valid baseline run (no invalid reason). */
    public boolean valid() {
        return invalidReasons.isEmpty();
    }

    /** True for a warm-up run, which is discarded. */
    public boolean warmup() {
        return label != null && label.endsWith("warmup");
    }

    /** This report with another label. */
    public LoadReport withLabel(String newLabel) {
        return new LoadReport(startedAt, baseUrl, orderCount, concurrency, fillSlices, duration, commandsApplied,
                walBytes, latencies, finalStates, newLabel, provenance, hops, limitingHop, nonFilled,
                nonFilledReasons, invalidReasons);
    }

    /**
     * Why a run is not a valid baseline (SPEC-0101 AC-1, AC-3); empty when it is.
     *
     * @param provenance what was measured; null or incomplete is invalid
     * @param orderCount orders submitted
     * @param outcomes per outcome, how many orders had it: terminal states, {@link #REFUSED},
     *     {@link #NOT_TERMINAL}
     * @param kafkaCommandsApplied commands oms-core applied from Kafka during the run (accepts and fills)
     * @param fillSlices fills per order
     * @param idleAtStart every hop's backlog was zero before the first submit
     */
    public static List<String> invalidReasons(Provenance provenance, int orderCount, Map<String, Long> outcomes,
            long kafkaCommandsApplied, int fillSlices, boolean idleAtStart) {
        List<String> reasons = new ArrayList<>();
        if (provenance == null || !provenance.complete()) {
            reasons.add("provenance incomplete: commit, tree state or images could not be read (n/a)");
        }
        if (provenance != null) {
            if (Boolean.FALSE.equals(provenance.treeClean())) {
                reasons.add("working tree not clean");
            }
            if (Boolean.FALSE.equals(provenance.onOriginMain())) {
                reasons.add("HEAD " + provenance.gitSha() + " is not on origin/main");
            }
            Instant commit = provenance.commitTime();
            if (commit != null && provenance.omsCoreImageCreated() != null && provenance.omsCoreImageCreated().isBefore(commit)) {
                reasons.add("oms-core image created " + provenance.omsCoreImageCreated() + ", before the commit " + commit);
            }
            if (commit != null && provenance.simulatorImageCreated() != null && provenance.simulatorImageCreated().isBefore(commit)) {
                reasons.add("exchange-simulator image created " + provenance.simulatorImageCreated() + ", before the commit " + commit);
            }
        }
        long filled = outcomes.getOrDefault("FILLED", 0L);
        if (filled != orderCount) {
            Map<String, Long> others = new TreeMap<>(outcomes);
            others.remove("FILLED");
            reasons.add((orderCount - filled) + " of " + orderCount + " orders not FILLED: " + others);
        }
        long expected = filled * (1 + fillSlices);
        if (kafkaCommandsApplied != expected) {
            reasons.add(String.format(Locale.ROOT,
                    "Kafka commands applied %d != %d FILLED x (1 accept + %d fill slices) = %d: other traffic, or"
                            + " OMS_LOAD_FILL_SLICES differs from the simulator's SIMULATOR_FILL_SLICES",
                    kafkaCommandsApplied, filled, fillSlices, expected));
        }
        if (!idleAtStart) {
            reasons.add("stack not idle at start: a hop's backlog was not zero (or unreadable) before the first submit");
        }
        return reasons;
    }

    /**
     * A timer's latency percentiles in milliseconds, over the observations of one run; null where
     * the run recorded none.
     *
     * @param count observations in the run
     */
    public record Percentiles(long count, Double p50Millis, Double p95Millis, Double p99Millis) {}
}
