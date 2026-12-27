package org.example.oms.load;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;

/** SPEC-0024 AC-5: the load suite's percentiles come from this run's histogram bucket deltas. */
class HistogramSnapshotTest {

    private static final String HISTOGRAM = "oms_order_time_to_ack";
    private static final double INF = Double.POSITIVE_INFINITY;

    private static final HistogramSnapshot BEFORE = snapshot(Map.of(1.0, 10.0, 5.0, 10.0, 10.0, 10.0, INF, 10.0));
    private static final HistogramSnapshot AFTER = snapshot(Map.of(1.0, 10.0, 5.0, 60.0, 10.0, 100.0, INF, 110.0));

    @Test
    void interpolatesQuantilesInMillisecondsFromThisRunsBucketDeltas() {
        // The run observed 100: none ≤1ms, 50 in (1ms,5ms], 40 in (5ms,10ms], 10 above 10ms.
        assertEquals(100, HistogramSnapshot.countBetween(BEFORE, AFTER, HISTOGRAM));
        assertEquals(5, HistogramSnapshot.quantileBetween(BEFORE, AFTER, HISTOGRAM, 0.50), 1e-9);
        assertEquals(10, HistogramSnapshot.quantileBetween(BEFORE, AFTER, HISTOGRAM, 0.90), 1e-9);
        assertEquals(10, HistogramSnapshot.quantileBetween(BEFORE, AFTER, HISTOGRAM, 0.99), 1e-9,
                "a quantile in the +Inf bucket is the highest finite bound");
        // Rank 75 is the 25th of the 40 in (5ms, 10ms]: 5ms + 5ms * 25/40.
        assertEquals(8.125, HistogramSnapshot.quantileBetween(BEFORE, AFTER, HISTOGRAM, 0.75), 1e-9);
    }

    @Test
    void aHistogramFirstSeenDuringTheRunCountsFromZero() {
        HistogramSnapshot empty = new HistogramSnapshot(Map.of());

        assertEquals(110, HistogramSnapshot.countBetween(empty, AFTER, HISTOGRAM));
        assertEquals(1, HistogramSnapshot.quantileBetween(empty, AFTER, HISTOGRAM, 0.05), 1);
    }

    @Test
    void noObservationsMeansNoQuantile() {
        assertNull(HistogramSnapshot.quantileBetween(BEFORE, BEFORE, HISTOGRAM, 0.5));
        assertNull(HistogramSnapshot.quantileBetween(BEFORE, BEFORE, "oms_order_unknown", 0.5));
        assertEquals(0, HistogramSnapshot.countBetween(BEFORE, BEFORE, "oms_order_unknown"));
    }

    private static HistogramSnapshot snapshot(Map<Double, Double> buckets) {
        return new HistogramSnapshot(Map.of(HISTOGRAM, new TreeMap<>(buckets)));
    }
}
