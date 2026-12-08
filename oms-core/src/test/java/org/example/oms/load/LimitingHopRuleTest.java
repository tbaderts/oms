package org.example.oms.load;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.example.oms.load.HopFigures.Hop;
import org.junit.jupiter.api.Test;

/** SPEC-0101 AC-5: the limiting hop is the most downstream hop with a significant backlog. */
class LimitingHopRuleTest {

    @Test
    void namesMostDownstreamSignificantBacklog() {
        // Only the relay queues: the relay limits.
        assertEquals(Hop.OUTBOX_RELAY, decide(400, 2, 0).hop());
        // The simulator queues, the consumer after it does not: the simulator limits, however large
        // the backlog in front of the relay was.
        assertEquals(Hop.EXCHANGE_SIMULATOR, decide(300, 250, 3).hop());
        // Only the consumer queues.
        assertEquals(Hop.COMMAND_CONSUMER, decide(0, 0, 600).hop());
    }

    @Test
    void upstreamBacklogDoesNotWinWhenDownstreamAlsoSignificant() {
        LimitingHopRule.Verdict verdict = decide(450, 300, 200);

        assertEquals(Hop.COMMAND_CONSUMER, verdict.hop());
        assertTrue(verdict.reasoning().contains("oms-core command consumer"), verdict.reasoning());
    }

    @Test
    void noneWhenNoHopSignificant() {
        LimitingHopRule.Verdict verdict = decide(9, 5, 0);

        assertNull(verdict.hop());
        assertTrue(verdict.reasoning().startsWith("none"), verdict.reasoning());
        assertTrue(verdict.reasoning().contains("submitting client"), verdict.reasoning());
    }

    @Test
    void thresholdIsMaxOfTenAndFivePercent() {
        // 500 processed: 5% is 25, above 10.
        assertEquals(25, LimitingHopRule.threshold(500));
        // 100 processed: 5% is 5, so the floor of 10 applies.
        assertEquals(10, LimitingHopRule.threshold(100));
        assertEquals(10, LimitingHopRule.threshold(0));
        // 1001 processed: 5% is 50.05, rounded up.
        assertEquals(51, LimitingHopRule.threshold(1001));

        // 1000 processed per hop: threshold 50. 49 is below, 50 is significant.
        assertNull(decide(49, 49, 49).hop());
        assertEquals(Hop.EXCHANGE_SIMULATOR, decide(0, 50, 49).hop());
    }

    @Test
    void reasoningStatesRuleAndThresholdsWithoutRateCrossCheck() {
        LimitingHopRule.Verdict verdict = decide(0, 250, 0);

        assertTrue(verdict.reasoning().contains("max(10, 5%"), verdict.reasoning());
        assertTrue(verdict.reasoning().contains("peak 250 >= 50"), verdict.reasoning());
        assertFalse(verdict.reasoning().toLowerCase(java.util.Locale.ROOT).contains("cross-check"), verdict.reasoning());
        assertFalse(verdict.reasoning().contains("20%"), verdict.reasoning());
    }

    @Test
    void unreadableBacklogIsNotSignificantButSaid() {
        List<HopFigures> hops = List.of(
                hop(Hop.OUTBOX_RELAY, 1000, 300L),
                hop(Hop.EXCHANGE_SIMULATOR, 1000, null),
                hop(Hop.COMMAND_CONSUMER, 1000, 0L));

        LimitingHopRule.Verdict verdict = LimitingHopRule.decide(hops);

        assertEquals(Hop.OUTBOX_RELAY, verdict.hop());
        assertTrue(verdict.reasoning().contains("unreadable"), verdict.reasoning());
    }

    /** Each hop processed 1000 messages in a 10 s run. */
    private static LimitingHopRule.Verdict decide(long relayPeak, long simulatorPeak, long consumerPeak) {
        return LimitingHopRule.decide(List.of(
                hop(Hop.OUTBOX_RELAY, 1000, relayPeak),
                hop(Hop.EXCHANGE_SIMULATOR, 1000, simulatorPeak),
                hop(Hop.COMMAND_CONSUMER, 1000, consumerPeak)));
    }

    private static HopFigures hop(Hop hop, long processed, Long peak) {
        return new HopFigures(hop, processed, processed / 10.0, peak, 0L, "rate", "backlog", null);
    }
}
