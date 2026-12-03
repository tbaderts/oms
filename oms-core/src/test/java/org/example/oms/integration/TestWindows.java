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
 *   <li><b>R3 — a fixed "a few more polls" sleep follows R2</b> and is {@link #QUIET}.</li>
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
    static final Duration CATCH_UP = Duration.ofSeconds(30);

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
