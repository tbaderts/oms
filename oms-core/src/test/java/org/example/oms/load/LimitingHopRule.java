package org.example.oms.load;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.example.oms.load.HopFigures.Hop;

/**
 * Names the hop of the asynchronous leg that limits throughput (SPEC-0101 AC-5).
 *
 * <p>Under a burst the hops form a tandem queue: work queues in front of the slowest hop, every hop
 * after it is starved (backlog near zero), and a hop before it only shows that the burst arrived
 * faster still. So: a hop's backlog is <em>significant</em> when its peak is at least
 * max(10, 5% of the messages it processed); the limiting hop is the most downstream hop with a
 * significant backlog. If none has one, the leg kept up and the limit is the submitting client.
 */
public final class LimitingHopRule {

    public static final String RULE = "a hop's backlog is significant when its peak >= max(10, 5% of the messages it"
            + " processed); the limiting hop is the most downstream hop with a significant backlog, so every hop"
            + " after it stays below its threshold";

    static final long FLOOR = 10;
    static final double SHARE = 0.05;

    /** The limiting hop, or null for none, with the reasoning that names the numbers. */
    public record Verdict(Hop hop, String reasoning) {}

    private LimitingHopRule() {}

    /** The significance threshold for a hop that processed this many messages. */
    static long threshold(long processed) {
        return Math.max(FLOOR, (long) Math.ceil(processed * SHARE - 1e-9));
    }

    /** @param upstreamToDownstream the hops, in the order a message passes them */
    public static Verdict decide(List<HopFigures> upstreamToDownstream) {
        List<String> lines = new ArrayList<>();
        HopFigures limiting = null;
        for (HopFigures hop : upstreamToDownstream) {
            long threshold = threshold(hop.processed());
            if (hop.peakBacklog() == null) {
                lines.add(hop.hop().label() + ": backlog unreadable, threshold " + threshold);
                continue;
            }
            boolean significant = hop.peakBacklog() >= threshold;
            lines.add(String.format(Locale.ROOT, "%s: peak %d %s %d (%s)", hop.hop().label(), hop.peakBacklog(),
                    significant ? ">=" : "<", threshold, significant ? "significant" : "not significant"));
            if (significant) {
                limiting = hop;
            }
        }
        String detail = String.join("; ", lines);
        if (limiting == null) {
            return new Verdict(null, "none: the asynchronous leg kept up and the limit is the submitting client. Rule: "
                    + RULE + ". " + detail + ".");
        }
        return new Verdict(limiting.hop(), limiting.hop().label() + ". Rule: " + RULE + ". " + detail + ".");
    }
}
