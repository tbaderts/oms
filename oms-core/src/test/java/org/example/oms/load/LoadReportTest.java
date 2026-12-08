package org.example.oms.load;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/** SPEC-0101 AC-1, AC-3: a run is a valid baseline only on a clean committed build with every order FILLED. */
class LoadReportTest {

    static final Instant COMMIT = Instant.parse("2026-12-08T08:00:00Z");
    static final String SHA = "7b71ce34a1b2c3d4e5f60718293a4b5c6d7e8f90";

    static Provenance clean() {
        return new Provenance(SHA, COMMIT, true, true, "sha256:aaaa", COMMIT.plusSeconds(600),
                "sha256:bbbb", COMMIT.plusSeconds(660), "Windows 11 10.0, 16 processors, docker 28.1.1");
    }

    @Test
    void validWhenEveryConditionHolds() {
        List<String> reasons = LoadReport.invalidReasons(clean(), 500, Map.of("FILLED", 500L), 1000, 1, true);

        assertEquals(List.of(), reasons);
        assertTrue(report(reasons).valid());
    }

    @Test
    void invalidWhenTreeDirtyNotOnOriginMainOrImageOlderThanCommit() {
        Provenance dirty = new Provenance(SHA, COMMIT, false, true, "sha256:aaaa", COMMIT.plusSeconds(1),
                "sha256:bbbb", COMMIT.plusSeconds(1), "h");
        Provenance notPushed = new Provenance(SHA, COMMIT, true, false, "sha256:aaaa", COMMIT.plusSeconds(1),
                "sha256:bbbb", COMMIT.plusSeconds(1), "h");
        Provenance staleCore = new Provenance(SHA, COMMIT, true, true, "sha256:aaaa", COMMIT.minusSeconds(1),
                "sha256:bbbb", COMMIT.plusSeconds(1), "h");
        Provenance staleSimulator = new Provenance(SHA, COMMIT, true, true, "sha256:aaaa", COMMIT.plusSeconds(1),
                "sha256:bbbb", COMMIT.minusSeconds(3600), "h");

        assertReason(dirty, "working tree not clean");
        assertReason(notPushed, "not on origin/main");
        assertReason(staleCore, "oms-core image");
        assertReason(staleSimulator, "exchange-simulator image");
    }

    @Test
    void invalidWhenProvenanceMissing() {
        Provenance unknown = new Provenance(null, null, null, null, null, null, null, null, "h");

        assertReason(unknown, "provenance incomplete");
        assertFalse(LoadReport.invalidReasons(null, 500, Map.of("FILLED", 500L), 1000, 1, true).isEmpty());
    }

    @Test
    void invalidUnlessEveryOrderFilled() {
        List<String> rejected = LoadReport.invalidReasons(clean(), 500, Map.of("FILLED", 498L, "REJ", 2L), 996, 1, true);
        List<String> refused = LoadReport.invalidReasons(clean(), 500, Map.of("FILLED", 499L, "REFUSED", 1L), 998, 1, true);
        List<String> stuck = LoadReport.invalidReasons(clean(), 500, Map.of("FILLED", 499L, "NOT_TERMINAL", 1L), 998, 1, true);

        assertTrue(rejected.stream().anyMatch(r -> r.contains("2 of 500 orders not FILLED")), rejected.toString());
        assertTrue(refused.stream().anyMatch(r -> r.contains("REFUSED=1")), refused.toString());
        assertTrue(stuck.stream().anyMatch(r -> r.contains("NOT_TERMINAL=1")), stuck.toString());
    }

    @Test
    void invalidWhenAppliedCommandsDoNotMatchFilledOrders() {
        List<String> reasons = LoadReport.invalidReasons(clean(), 500, Map.of("FILLED", 500L), 1003, 1, true);

        assertTrue(reasons.stream().anyMatch(r -> r.contains("Kafka commands applied 1003")), reasons.toString());
    }

    @Test
    void invalidWhenNotIdleAtStart() {
        List<String> reasons = LoadReport.invalidReasons(clean(), 500, Map.of("FILLED", 500L), 1000, 1, false);

        assertTrue(reasons.stream().anyMatch(r -> r.contains("not idle at start")), reasons.toString());
    }

    @Test
    void warmupIsKnownByItsLabel() {
        assertTrue(report(List.of()).withLabel("500-warmup").warmup());
        assertFalse(report(List.of()).withLabel("500-run1").warmup());
    }

    private static void assertReason(Provenance provenance, String expected) {
        List<String> reasons = LoadReport.invalidReasons(provenance, 500, Map.of("FILLED", 500L), 1000, 1, true);
        assertTrue(reasons.stream().anyMatch(r -> r.contains(expected)), expected + " in " + reasons);
    }

    static LoadReport report(List<String> invalidReasons) {
        return new LoadReport(Instant.parse("2026-12-08T10:00:00Z"), "http://localhost:8090", 500, 8, 1,
                Duration.ofSeconds(10), 1500, null, Map.of(), Map.of("FILLED", 500L),
                "500-run1", clean(), List.of(), null, Map.of(), Map.of(), invalidReasons);
    }
}
