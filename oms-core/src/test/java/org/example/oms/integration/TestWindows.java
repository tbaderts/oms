package org.example.oms.integration;

import java.time.Duration;
import java.util.Map;
import java.util.Set;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.common.TopicPartition;

/**
 * How long integration tests wait for something that should, or should not, happen (SPEC-0091).
 *
 * <ul>
 *   <li><b>R1 — a positive lookup returns when it has what it expects.</b> A test that expects
 *       {@code n} records stops reading as soon as it has {@code n}, then reads {@link #SETTLE} more so
 *       that a duplicate still shows in its size assertion. Its deadline is an upper bound, not a
 *       wait.</li>
 *   <li><b>R2 — a negative window is at least twice the slowest interval it watches.</b> In tests
 *       the outbox relay polls every 200 ms, and the consumer's retry back-off and concurrency
 *       back-off are capped at 0.5 s ({@code AbstractKafkaPostgresIntegrationTest
 *       .registerCommonProperties}), so "nothing more happens" is watched for {@link #QUIET}. A
 *       window that watches something slower keeps its own, longer length. A window that reads a
 *       topic from the start counts from the moment the reader has caught up ({@link QuietWatch}).</li>
 *   <li><b>R3 — a negative window is watched, never slept through</b> ({@link Await#holdsFor}): it
 *       fails as soon as what must not happen happens (SPEC-0113).</li>
 *   <li><b>R4 — every deadline is a constant here</b> (SPEC-0113). A positive wait uses {@link #PATIENT},
 *       long enough for a machine under load, and costs that time only when it fails.</li>
 * </ul>
 */
final class TestWindows {

    /** How long a positive lookup reads on after it has what it expects, to catch a duplicate. */
    static final Duration SETTLE = Duration.ofMillis(500);

    /**
     * How long a test watches for something that must not happen: at least twice the 0.5 s back-off
     * cap and five times the 200 ms relay poll.
     */
    static final Duration QUIET = Duration.ofSeconds(1);

    /** How long a {@link QuietWatch} lets a consumer take to catch up before the test fails. */
    static final Duration CATCH_UP = Duration.ofSeconds(60);

    /**
     * The deadline of a positive wait: a command applied, a record published, a leader elected. It
     * returns as soon as the condition holds, so it costs this long only when the test fails.
     */
    static final Duration PATIENT = Duration.ofSeconds(60);

    /** The deadline of a wait on the archive replica, a new subscription's initial table sync included. */
    static final Duration REPLICATION = Duration.ofSeconds(120);

    /** A watched window on the replica heartbeat: twice its 1 s interval (R2). */
    static final Duration HEARTBEAT_QUIET = Duration.ofSeconds(2);

    /** The step between two evaluations of a condition ({@link Await}); also a consumer's poll timeout. */
    static final Duration POLL_STEP = Duration.ofMillis(100);

    /** How far ahead of its own creation a GTD order of a scheduler test is due. */
    static final Duration GTD_LEAD = Duration.ofSeconds(5);

    /**
     * The relay poll interval of {@code OutboxNudgeIntegrationTest}, in ms: ten times {@link #PATIENT},
     * so a record that arrives within {@code PATIENT} cannot have been published by the poll.
     */
    static final long NUDGE_POLL_MS = 600_000L;

    /**
     * SPEC-0048's relay handover promise: from the old leader releasing its lock to the new one holding
     * leadership. Only the handover is held to it, not the new leader's first send (SPEC-0113 D12).
     */
    static final Duration HANDOVER = Duration.ofSeconds(10);

    /**
     * How long a test container may take to start and report itself ready. Testcontainers' default of
     * 60 s is not enough for a Postgres starting while the CPU is saturated (SPEC-0113 AC-1).
     */
    static final Duration CONTAINER_START = Duration.ofMinutes(3);

    /**
     * How far ahead a test schedules an end-of-day cutoff: longer than the test can take under load,
     * second instances' start-ups included, so the cutoff neither fires during the test nor passes
     * before the test's orders are due (SPEC-0113 AC-1).
     */
    static final Duration CUTOFF_LEAD = Duration.ofMinutes(10);

    private TestWindows() {}

    /**
     * R2 for a consumer that reads a topic from the start: the quiet window counts only from the moment
     * the consumer has read up to the end its partitions had when they were assigned. Otherwise a slow
     * group join, or a long topic to read through, would use up the window before the records it
     * should watch were even read. Use it as {@code do { poll and collect } while (watch.keepReading());}.
     */
    static final class QuietWatch {
        private final Consumer<?, ?> consumer;
        private final long quietNanos;
        private final long giveUp;
        private Map<TopicPartition, Long> end;
        private long quietUntil;
        private boolean caughtUp;

        QuietWatch(Consumer<?, ?> consumer, Duration quiet) {
            this.consumer = consumer;
            this.quietNanos = quiet.toNanos();
            this.giveUp = System.nanoTime() + CATCH_UP.toNanos();
        }

        /**
         * Call after each poll. True while the consumer is still catching up, or within the quiet
         * window after that; fails the test if it has not caught up within {@link #CATCH_UP}, so that
         * a negative assertion never passes on records that were simply not read yet.
         */
        boolean keepReading() {
            long now = System.nanoTime();
            if (caughtUp) {
                return now < quietUntil;
            }
            if (now - giveUp > 0) {
                throw new IllegalStateException("consumer did not catch up within " + CATCH_UP);
            }
            Set<TopicPartition> assigned = consumer.assignment();
            if (assigned.isEmpty()) {
                return true;
            }
            if (end == null) {
                end = consumer.endOffsets(assigned);
            }
            for (TopicPartition partition : assigned) {
                if (consumer.position(partition) < end.getOrDefault(partition, 0L)) {
                    return true;
                }
            }
            caughtUp = true;
            quietUntil = now + quietNanos;
            return true;
        }
    }
}
