package org.example.oms.load;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * One hop of the asynchronous leg over one load run (SPEC-0101 AC-4): what it processed, its rate,
 * and the backlog in front of it at its peak and at the end, each naming its source.
 *
 * @param hop which hop, upstream to downstream
 * @param processed messages the hop processed during the run (a counter's delta)
 * @param ratePerSecond processed / run duration
 * @param peakBacklog the largest sampled input backlog; null when no sample could read it
 * @param endBacklog the last sample's input backlog; null when it could not be read
 * @param rateSource the metric the processed count was read from
 * @param backlogSource the metric or command the backlog was read from
 * @param note supporting figures, e.g. the hop's output count; may be null
 */
public record HopFigures(
        Hop hop,
        long processed,
        double ratePerSecond,
        Long peakBacklog,
        Long endBacklog,
        String rateSource,
        String backlogSource,
        String note) {

    /** The hops, in the order a message passes them. */
    public enum Hop {
        OUTBOX_RELAY("outbox relay"),
        EXCHANGE_SIMULATOR("exchange simulator"),
        COMMAND_CONSUMER("oms-core command consumer");

        private final String label;

        Hop(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    public static HopFigures of(Hop hop, long processed, Duration duration, List<HopSampler.HopSample> samples,
            Function<HopSampler.HopSample, Long> backlog, String rateSource, String backlogSource, String note) {
        double seconds = duration.toNanos() / 1e9;
        Long peak = samples.stream().map(backlog).filter(Objects::nonNull).max(Long::compare).orElse(null);
        Long end = samples.isEmpty() ? null : backlog.apply(samples.getLast());
        return new HopFigures(hop, processed, seconds <= 0 ? 0 : processed / seconds, peak, end, rateSource, backlogSource, note);
    }
}
