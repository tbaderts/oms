package org.example.oms.load;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

/** SPEC-0101 AC-4: each hop's backlog is sampled during the run; rate, peak and end come from it. */
class HopSamplerTest {

    @Test
    void peakAndEndBacklogFromSamples() {
        Instant t0 = Instant.parse("2026-12-08T10:00:00Z");
        List<HopSampler.HopSample> samples = List.of(
                new HopSampler.HopSample(t0, 0L, 0.0, 0L, 0L),
                new HopSampler.HopSample(t0.plusMillis(500), 40L, 1.5, 120L, 3L),
                new HopSampler.HopSample(t0.plusMillis(1000), 90L, 2.0, 60L, null),
                new HopSampler.HopSample(t0.plusMillis(1500), 5L, 0.2, 2L, 1L));

        HopFigures relay = HopFigures.of(HopFigures.Hop.OUTBOX_RELAY, 1000, Duration.ofSeconds(4), samples,
                HopSampler.HopSample::outboxPending, "Δ oms_outbox_publish_*_count", "oms_outbox_pending", null);
        HopFigures simulator = HopFigures.of(HopFigures.Hop.EXCHANGE_SIMULATOR, 500, Duration.ofSeconds(4), samples,
                HopSampler.HopSample::ordersLag, "Δ simulator_orders_received_total", "lag exchange-simulator/oms_orders", "acks+fills 1000");
        HopFigures consumer = HopFigures.of(HopFigures.Hop.COMMAND_CONSUMER, 1000, Duration.ofSeconds(4), samples,
                HopSampler.HopSample::commandsLag, "Δ oms_commands_consumed_total", "lag orders-group/commands", null);

        assertEquals(250.0, relay.ratePerSecond(), 1e-9);
        assertEquals(90L, relay.peakBacklog());
        assertEquals(5L, relay.endBacklog());
        assertEquals(125.0, simulator.ratePerSecond(), 1e-9);
        assertEquals(120L, simulator.peakBacklog());
        assertEquals(2L, simulator.endBacklog());
        assertEquals("acks+fills 1000", simulator.note());
        assertEquals(3L, consumer.peakBacklog(), "a failed sample is skipped, not counted as zero");
        assertEquals(1L, consumer.endBacklog());
        assertEquals("oms_outbox_pending", relay.backlogSource());
        assertEquals("Δ oms_outbox_publish_*_count", relay.rateSource());
    }

    @Test
    void noSamplesGiveNullBacklog() {
        HopFigures figures = HopFigures.of(HopFigures.Hop.OUTBOX_RELAY, 0, Duration.ZERO, List.of(),
                HopSampler.HopSample::outboxPending, "r", "b", null);

        assertNull(figures.peakBacklog());
        assertNull(figures.endBacklog());
        assertEquals(0.0, figures.ratePerSecond());
    }

    @Test
    void failingSourceGivesNullSample() {
        HopSampler sampler = new HopSampler(
                () -> 4L,
                () -> { throw new IllegalStateException("scrape failed"); },
                () -> { throw new IllegalStateException("broker down"); },
                () -> 0L,
                Duration.ofMillis(10));

        HopSampler.HopSample sample = sampler.sample();

        assertEquals(4L, sample.outboxPending());
        assertNull(sample.outboxOldestAgeSeconds());
        assertNull(sample.ordersLag());
        assertEquals(0L, sample.commandsLag());
    }

    @Test
    void samplesUntilStoppedAndTakesALastSample() throws InterruptedException {
        AtomicLong pending = new AtomicLong(3);
        HopSampler sampler = new HopSampler(pending::get, () -> 0.0, () -> 0L, () -> 0L, Duration.ofMillis(10));

        sampler.start();
        Thread.sleep(100);
        pending.set(0);
        List<HopSampler.HopSample> samples = sampler.stop();

        assertTrue(samples.size() >= 3, "sampled every 10 ms: " + samples.size());
        assertEquals(3L, samples.getFirst().outboxPending());
        assertEquals(0L, samples.getLast().outboxPending(), "stop() ends with a fresh sample");
    }

    @Test
    void awaitIdleTimesOut() {
        HopSampler busy = new HopSampler(() -> 1L, () -> 0.0, () -> 0L, () -> 0L, Duration.ofMillis(10));
        HopSampler idle = new HopSampler(() -> 0L, () -> 0.0, () -> 0L, () -> 0L, Duration.ofMillis(10));
        HopSampler unreadable = new HopSampler(() -> 0L, () -> 0.0, () -> null, () -> 0L, Duration.ofMillis(10));

        assertFalse(busy.awaitIdle(Duration.ofMillis(100)));
        assertTrue(idle.awaitIdle(Duration.ofMillis(100)));
        assertFalse(unreadable.awaitIdle(Duration.ofMillis(100)), "an unreadable backlog is not idle");
    }
}
