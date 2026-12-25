package org.example.oms.profile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;

import org.junit.jupiter.api.Test;

/** SPEC-0116 AC-2 and AC-3: per-span statistics, self time, unattributed time and the verdict. */
class CreatePathProfileTest {

    static final String ENTRY = SpanTree.ENTRY_NAME;
    static final String SECURED = ENTRY + " > secured request";
    static final String PIPELINE = SECURED + " > pipeline OrderCreationPipeline";

    private static final long MS = 1_000_000L;

    /** One span, times in ms. */
    static SpanTree.Span span(String id, String parent, String name, double startMs, double endMs) {
        return new SpanTree.Span(id, parent, name, "oms-core", parent == null ? "SPAN_KIND_SERVER" : "SPAN_KIND_INTERNAL",
                Math.round(startMs * MS), Math.round(endMs * MS), new ArrayList<>());
    }

    /**
     * A create: the entry span over [0, total], a "secured request" over [0.5, total − 0.5], and the
     * pipeline inside it with the given task durations laid end to end from 1 ms; whatever is left
     * is the pipeline's self time.
     */
    static SpanTree create(double total, double... tasks) {
        List<SpanTree.Span> spans = new ArrayList<>();
        spans.add(span("e", null, ENTRY, 0, total));
        spans.add(span("s", "e", "secured request", 0.5, total - 0.5));
        spans.add(span("p", "s", "pipeline OrderCreationPipeline", 1, total - 1));
        double at = 1;
        for (int i = 0; i < tasks.length; i++) {
            spans.add(span("t" + i, "p", "task T" + i, at, at + tasks[i]));
            at += tasks[i];
        }
        return SpanTree.of(spans);
    }

    static List<SpanTree> repeat(int times, IntFunction<SpanTree> trace) {
        List<SpanTree> traces = new ArrayList<>();
        for (int i = 1; i <= times; i++) {
            traces.add(trace.apply(i));
        }
        return traces;
    }

    @Test
    void medianAndP99PerSpanPathNearestRank() {
        // Entry durations 11..110 ms: task T0 lasts i ms, everything else is fixed.
        List<SpanTree> traces = repeat(100, i -> create(10 + i, i));

        CreatePathProfile profile = CreatePathProfile.of(traces);

        assertEquals(100, profile.traceCount());
        CreatePathProfile.PathStats task = profile.path(PIPELINE + " > task T0").orElseThrow();
        assertEquals(100, task.traces());
        assertEquals(50.0, task.medianMillis(), 1e-9, "the ceil(0.5 × 100) = 50th smallest");
        assertEquals(99.0, task.p99Millis(), 1e-9, "the ceil(0.99 × 100) = 99th smallest");
        assertEquals(50.0, task.medianSelfMillis(), 1e-9, "a leaf's self time is its duration");
        assertEquals(60.0, profile.entryMedianMillis(), 1e-9);
        assertEquals(109.0, profile.entryP99Millis(), 1e-9);
        assertEquals(1.0, profile.unattributedMedianMillis(), 1e-9, "0.5 ms either side of secured request");
        assertEquals(CreatePathProfile.nearestRank(List.of(3.0, 1.0, 2.0), 0.5), 2.0, 1e-9);
        assertEquals(CreatePathProfile.nearestRank(List.of(7.0), 0.99), 7.0, 1e-9);
    }

    @Test
    void selfTimeUsesUnionOfOverlappingChildren() {
        // Parent [0, 10]; children [1, 5] and [3, 8] overlap, union 7 ms; a third child [9, 12]
        // sticks out of the parent and is clipped to [9, 10].
        SpanTree tree = SpanTree.of(List.of(
                span("e", null, ENTRY, 0, 10),
                span("a", "e", "a", 1, 5),
                span("b", "e", "b", 3, 8),
                span("c", "e", "c", 9, 12)));

        Map<String, Long> self = CreatePathProfile.selfTimes(tree.roots().getFirst());

        assertEquals(2 * MS, self.get(ENTRY), "10 − (7 + 1)");
        assertEquals(4 * MS, self.get(ENTRY + " > a"));
        assertEquals(1 * MS, self.get(ENTRY + " > c"), "clipped to the parent");
    }

    /** SPEC-0148: the publish is in the create's trace, after the response or while it is being written. */
    @Test
    void leavesOutWhatIsPublishedForTheCreate() {
        SpanTree.Span entry = SpanTree.of(List.of(
                span("e", null, ENTRY, 0, 10),
                span("p", "e", "pipeline OrderCreationPipeline", 1, 9),
                span("t", "p", "task PublishOrderEventTask", 1, 9),
                span("o", "t", "outbox publish orders", 8, 14),
                span("k", "o", "orders send", 9, 13),
                span("c", "k", "commands process", 20, 30))).createEntry().orElseThrow();

        String pipeline = ENTRY + " > pipeline OrderCreationPipeline";
        String task = pipeline + " > task PublishOrderEventTask";
        assertThat(CreatePathProfile.selfTimes(entry)).containsOnlyKeys(ENTRY, pipeline, task).containsEntry(task, 8 * MS);

        List<SpanTree> traces = new ArrayList<>();
        for (int i = 0; i < CreatePathProfile.MIN_TRACES; i++) {
            traces.add(SpanTree.of(List.of(span("e", null, ENTRY, 0, 10),
                    span("p", "e", "pipeline OrderCreationPipeline", 1, 9), span("o", "p", "outbox publish orders", 8, 14))));
        }
        assertThat(CreatePathProfile.of(traces).paths()).extracting(CreatePathProfile.PathStats::path).containsExactly(ENTRY, pipeline);
    }

    @Test
    void selfTimesSumToEntryDuration() throws IOException {
        SpanTree trace = SpanTree.parse(SpanTreeTest.fixture());
        SpanTree.Span entry = trace.createEntry().orElseThrow();

        Map<String, Long> self = CreatePathProfile.selfTimes(entry);

        assertEquals(entry.durationNanos(), self.values().stream().mapToLong(Long::longValue).sum());
        String validate = PIPELINE.replace("secured request", "secured request > OrderCreateCommandProcessor#process")
                + " > task ValidateOrderTask";
        assertEquals(75.792495 - 1.120431, self.get(validate) / 1e6, 1e-6, "the task minus its price call");
        assertTrue(self.containsKey(validate + " > http get > http get /api/market-data/quotes/{symbol} [oms-price-service]"),
                "a span of another service names its service in the path");
    }

    @Test
    void reportsTheGapsBeforeAndAfterTheProcessor() {
        // secured request [0.5, 59.5], processor [43, 53]: 42.5 ms before it, 6.5 ms after it.
        CreatePathProfile profile = CreatePathProfile.of(repeat(100, i -> SpanTree.of(List.of(
                span("e", null, ENTRY, 0, 60),
                span("s", "e", "secured request", 0.5, 59.5),
                span("c", "s", "OrderCreateCommandProcessor#process", 43, 53),
                span("p", "c", "pipeline OrderCreationPipeline", 43.5, 52.5)))));

        CreatePathProfile.ProcessorGaps gaps = profile.processorGaps();

        assertEquals(100, gaps.traces());
        assertEquals(42.5, gaps.beforeMedianMillis(), 1e-9);
        assertEquals(42.5, gaps.beforeP99Millis(), 1e-9);
        assertEquals(6.5, gaps.afterMedianMillis(), 1e-9);
        assertEquals(6.5, gaps.afterP99Millis(), 1e-9);
    }

    @Test
    void keepsOnlyCreatesStartingWithinTheRun() {
        List<SpanTree> traces = new ArrayList<>();
        for (double startMs : new double[] {1000, 2000, 3000, 3000.5}) {
            traces.add(SpanTree.of(List.of(
                    span("e", null, ENTRY, startMs, startMs + 10),
                    span("p", "e", "pipeline OrderCreationPipeline", startMs + 1, startMs + 9))));
        }
        traces.add(SpanTree.of(List.of(span("x", null, "http get /api/query/orders", 2000, 2005))));

        List<SpanTree> kept = CreatePathProfile.startingWithin(traces,
                Instant.ofEpochMilli(1500), Instant.ofEpochMilli(3000));

        assertEquals(List.of(2000.0, 3000.0),
                kept.stream().map(t -> t.createEntry().orElseThrow().startNanos() / 1e6).toList(),
                "the start bound is inclusive; before, after and non-creates are dropped");
    }

    @Test
    void refusesFewerThan100Traces() {
        List<SpanTree> traces = repeat(99, i -> create(20, 5));
        traces.add(SpanTree.of(List.of(span("x", null, "http get /api/query/orders", 0, 5))));

        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class, () -> CreatePathProfile.of(traces));

        assertTrue(refused.getMessage().contains("99"), refused.getMessage());
    }

    @Test
    void namesShortestPrefixReachingHalfTheMedian() {
        // Self times: T0 40, T1 30, T2 20, pipeline 8, secured request 1, entry 1; entry 100.
        CreatePathProfile profile = CreatePathProfile.of(repeat(100, i -> create(100, 40, 30, 20)));

        CreatePathProfile.Verdict verdict = profile.verdict();

        assertEquals(CreatePathProfile.MEDIAN, verdict.basis());
        assertEquals(List.of(PIPELINE + " > task T0", PIPELINE + " > task T1"), verdict.paths(),
                "40 falls short of 50, 40 + 30 reaches it");
        assertEquals(70.0, verdict.coveredMillis(), 1e-9);
        assertEquals(100.0, verdict.entryMillis(), 1e-9);
        assertTrue(verdict.reachedHalf());
    }

    @Test
    void fallsBackToMeansWhenMediansFallShort() {
        // Each create spends 90 ms in one of three tasks, so the median self time of every task is 0.
        CreatePathProfile profile = CreatePathProfile.of(repeat(100, i -> switch (i % 3) {
            case 1 -> create(100, 90, 0, 0);
            case 2 -> create(100, 0, 90, 0);
            default -> create(100, 0, 0, 90);
        }));

        CreatePathProfile.Verdict verdict = profile.verdict();

        assertEquals(CreatePathProfile.MEAN, verdict.basis(), "medians sum to 10 of 100");
        assertEquals(List.of(PIPELINE + " > task T0", PIPELINE + " > task T1"), verdict.paths());
        assertEquals(34 * 0.9 + 33 * 0.9, verdict.coveredMillis(), 1e-9);
        assertEquals(100.0, verdict.entryMillis(), 1e-9);
        assertTrue(verdict.reachedHalf());
    }

    @Test
    void growthWhenRatioAtLeastTwoAndDeltaAtLeastOneMs() {
        CreatePathProfile c8 = CreatePathProfile.of(repeat(100, i -> create(100, 40, 30, 20)));
        CreatePathProfile c1 = CreatePathProfile.of(repeat(100, i -> create(70, 10, 29, 20)));

        CreatePathProfile.Comparison comparison = CreatePathProfile.compare(c1, c8);

        assertEquals(CreatePathProfile.MEDIAN, comparison.basis());
        CreatePathProfile.Growth t0 = comparison.rows().get(0);
        assertEquals(PIPELINE + " > task T0", t0.path());
        assertEquals(10.0, t0.c1Millis(), 1e-9);
        assertEquals(40.0, t0.c8Millis(), 1e-9);
        assertEquals(4.0, t0.ratio(), 1e-9);
        assertEquals(30.0, t0.deltaMillis(), 1e-9);
        assertEquals(CreatePathProfile.GROWS, t0.trend());
        assertEquals(CreatePathProfile.FLAT, comparison.rows().get(1).trend(), "29 to 30 ms");
        assertEquals(CreatePathProfile.GROWS, CreatePathProfile.trend(1.0, 2.0), "ratio 2 and delta 1 exactly");
        assertEquals(CreatePathProfile.FLAT, CreatePathProfile.trend(0.3, 0.9), "ratio 3 but delta 0.6 ms");
        assertEquals(CreatePathProfile.FLAT, CreatePathProfile.trend(10.0, 19.9), "delta 9.9 but ratio under 2");
        assertEquals(CreatePathProfile.GROWS, CreatePathProfile.trend(0.0, 1.5), "absent at concurrency 1");
    }
}
