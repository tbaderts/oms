package org.omslab.core.load;

import java.util.Map;
import java.util.TreeMap;

/**
 * The cumulative buckets of the load suite's histograms at one moment, by histogram and upper bound
 * in milliseconds (SPEC-0024, SPEC-0168), read by {@link MimirHistograms}. Two of them give the count
 * and the quantiles of a run.
 */
public record HistogramSnapshot(Map<String, TreeMap<Double, Double>> histograms) {

    /** The histogram's cumulative bucket counts by upper bound; empty when it has recorded nothing. */
    public TreeMap<Double, Double> buckets(String histogram) {
        return histograms.getOrDefault(histogram, new TreeMap<>());
    }

    /** The number of observations so far: the +Inf bucket. */
    public long count(String histogram) {
        return Math.round(buckets(histogram).getOrDefault(Double.POSITIVE_INFINITY, 0.0));
    }

    /**
     * The q-quantile of the observations a histogram recorded between {@code before} and
     * {@code after}, interpolated linearly within the bucket as PromQL's {@code histogram_quantile}
     * does. Null when there were none. A quantile in the +Inf bucket is the highest finite bound.
     */
    public static Double quantileBetween(HistogramSnapshot before, HistogramSnapshot after, String histogram, double q) {
        TreeMap<Double, Double> start = before.buckets(histogram);
        TreeMap<Double, Double> end = after.buckets(histogram);
        TreeMap<Double, Double> delta = new TreeMap<>();
        end.forEach((le, count) -> delta.put(le, count - start.getOrDefault(le, 0.0)));
        return quantile(delta, q);
    }

    /** The number of observations between two snapshots: the +Inf bucket's delta. */
    public static long countBetween(HistogramSnapshot before, HistogramSnapshot after, String histogram) {
        return after.count(histogram) - before.count(histogram);
    }

    static Double quantile(TreeMap<Double, Double> cumulative, double q) {
        if (cumulative.isEmpty()) {
            return null;
        }
        double total = cumulative.lastEntry().getValue();
        if (total <= 0) {
            return null;
        }
        double rank = q * total;
        double lowerBound = 0;
        double lowerCount = 0;
        for (Map.Entry<Double, Double> bucket : cumulative.entrySet()) {
            double upper = bucket.getKey();
            double count = bucket.getValue();
            if (count >= rank) {
                if (Double.isInfinite(upper)) {
                    return lowerBound;
                }
                double inBucket = count - lowerCount;
                return inBucket <= 0 ? upper : lowerBound + (upper - lowerBound) * (rank - lowerCount) / inBucket;
            }
            lowerBound = upper;
            lowerCount = count;
        }
        return lowerBound;
    }
}
