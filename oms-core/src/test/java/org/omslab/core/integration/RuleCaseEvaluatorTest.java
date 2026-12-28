package org.omslab.core.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.omslab.core.integration.RuleCaseEvaluator.Rule;
import org.junit.jupiter.api.Test;

/** The case notation and the pending period of {@link RuleCaseEvaluator} (SPEC-0168 AC-5). */
class RuleCaseEvaluatorTest {

    private static final Duration STEP = Duration.ofSeconds(30);
    private static final Rule RULE = new Rule("m > 0", Duration.ofMinutes(1), Map.of("severity", "critical"));

    @Test
    void valuesExpandRepeatsIncrementsAndGaps() {
        assertEquals(List.of(0.0, 0.0, 0.0, 5.0), RuleCaseEvaluator.values("0x2 5"));
        assertEquals(List.of(10.0, 12.5, 15.0), RuleCaseEvaluator.values("10+2.5x2"));
        assertEquals(List.of(3.0, 2.0, 1.0), RuleCaseEvaluator.values("3-1x2"));
        assertEquals(Arrays.asList(1.0, null, null, null), RuleCaseEvaluator.values("1 _ _x2"));
        assertThrows(IllegalArgumentException.class, () -> RuleCaseEvaluator.values("1 stale"));
    }

    @Test
    void durationsAddTheirParts() {
        assertEquals(Duration.ofSeconds(90), RuleCaseEvaluator.duration("1m30s"));
        assertEquals(Duration.ofHours(2), RuleCaseEvaluator.duration("2h"));
        assertThrows(IllegalArgumentException.class, () -> RuleCaseEvaluator.duration("1d"));
    }

    @Test
    void aGaugeCarriesTheLabelsAndLeavesMissingSamplesOut() {
        var gauge = RuleCaseEvaluator.gauge("m{a=\"x\"}", Arrays.asList(1.0, null, 2.0), Instant.ofEpochSecond(100), Duration.ofSeconds(15));

        var attributes = List.of(Map.of("key", "a", "value", Map.of("stringValue", "x")));
        assertEquals(Map.of("name", "m", "gauge", Map.of("dataPoints", List.of(
                Map.of("timeUnixNano", "100000000000", "asDouble", 1.0, "attributes", attributes),
                Map.of("timeUnixNano", "130000000000", "asDouble", 2.0, "attributes", attributes)))), gauge);
        assertNull(RuleCaseEvaluator.gauge("m", Arrays.asList(null, null), Instant.EPOCH, STEP));
    }

    @Test
    void anAlertFiresOnceItsSeriesWasThereForThePendingPeriod() {
        Map<Map<String, String>, Set<Long>> steps = Map.of(Map.of("__name__", "m", "a", "x"), Set.of(60L, 90L, 120L));

        assertEquals(List.of(), firing(steps, "1m30s"));
        assertEquals(List.of(Map.of("a", "x", "severity", "critical")), firing(steps, "2m"));
        assertEquals(List.of(Map.of("a", "x", "severity", "critical")), firing(steps, "2m15s"));
        assertEquals(List.of(), firing(steps, "2m30s"), "the series has gone");
    }

    @Test
    void aGapStartsThePendingPeriodAgain() {
        assertEquals(List.of(), firing(Map.of(Map.of(), Set.of(0L, 30L, 60L, 120L, 150L)), "2m30s"));
    }

    @Test
    void alertsAreComparedWithoutOrderButWithTheirNumber() {
        Map<String, String> a = Map.of("a", "1");
        Map<String, String> b = Map.of("b", "2");

        assertTrue(RuleCaseEvaluator.sameAlerts(List.of(a, b), List.of(b, a)));
        assertFalse(RuleCaseEvaluator.sameAlerts(List.of(a), List.of(a, a)));
        assertFalse(RuleCaseEvaluator.sameAlerts(List.of(a, a), List.of(a, b)));
        assertFalse(RuleCaseEvaluator.sameAlerts(List.of(), List.of(a)));
    }

    private static List<Map<String, String>> firing(Map<Map<String, String>, Set<Long>> steps, String at) {
        return RuleCaseEvaluator.firing(steps, RULE, RuleCaseEvaluator.duration(at), STEP);
    }
}
