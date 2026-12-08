package org.example.oms.load;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Samples the backlog in front of each hop of the asynchronous leg during a load run (SPEC-0101
 * AC-4): the outbox's pending rows, the simulator group's lag on the orders topic and oms-core's lag
 * on the commands topic. One thread, every {@code OMS_LOAD_SAMPLE_MS} (500 ms by default). A source
 * that fails gives null for its field, not an exception.
 */
public final class HopSampler {

    public static final Duration DEFAULT_INTERVAL = Duration.ofMillis(500);
    public static final Duration DEFAULT_IDLE_TIMEOUT = Duration.ofSeconds(60);

    /** One sample; a field is null when its source could not be read. */
    public record HopSample(Instant at, Long outboxPending, Double outboxOldestAgeSeconds, Long ordersLag, Long commandsLag) {

        /** Every backlog was read and is zero. */
        boolean idle() {
            return Long.valueOf(0).equals(outboxPending) && Long.valueOf(0).equals(ordersLag)
                    && Long.valueOf(0).equals(commandsLag);
        }
    }

    private final Supplier<Long> outboxPending;
    private final Supplier<Double> outboxOldestAge;
    private final Supplier<Long> ordersLag;
    private final Supplier<Long> commandsLag;
    private final Duration interval;
    private final List<HopSample> samples = new ArrayList<>();
    private ScheduledExecutorService executor;

    public HopSampler(Supplier<Long> outboxPending, Supplier<Double> outboxOldestAge, Supplier<Long> ordersLag,
            Supplier<Long> commandsLag, Duration interval) {
        this.outboxPending = outboxPending;
        this.outboxOldestAge = outboxOldestAge;
        this.ordersLag = ordersLag;
        this.commandsLag = commandsLag;
        this.interval = interval;
    }

    /** Takes one sample now, without recording it. */
    public HopSample sample() {
        return new HopSample(Instant.now(), read(outboxPending), read(outboxOldestAge), read(ordersLag), read(commandsLag));
    }

    /** Polls until every backlog reads zero; false when the timeout passes first. */
    public boolean awaitIdle(Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (true) {
            if (sample().idle()) {
                return true;
            }
            if (System.nanoTime() > deadline) {
                return false;
            }
            try {
                Thread.sleep(interval.toMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    /** Starts sampling every interval, from now. */
    public synchronized void start() {
        if (executor != null) {
            throw new IllegalStateException("already started");
        }
        executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "load-hop-sampler");
            thread.setDaemon(true);
            return thread;
        });
        executor.scheduleAtFixedRate(this::record, 0, interval.toMillis(), TimeUnit.MILLISECONDS);
    }

    /** Stops sampling, takes a last sample (the end backlog) and returns them all in order. */
    public List<HopSample> stop() {
        ScheduledExecutorService running;
        synchronized (this) {
            running = executor;
            executor = null;
        }
        if (running != null) {
            running.shutdown();
            try {
                running.awaitTermination(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        record();
        synchronized (samples) {
            return List.copyOf(samples);
        }
    }

    private void record() {
        HopSample sample = sample();
        synchronized (samples) {
            samples.add(sample);
        }
    }

    private static <T> T read(Supplier<T> source) {
        try {
            return source.get();
        } catch (RuntimeException e) {
            return null;
        }
    }
}
