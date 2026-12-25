package org.example.oms.config;

import org.example.oms.service.command.ConcurrencyFailures;
import org.example.oms.service.command.KeyHeldException;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.ExponentialBackOff;

/**
 * How a failed command is retried on the Kafka listener (SPEC-0048).
 *
 * <p>A concurrency failure (a lost race for the order's next version, a lock timeout or a deadlock)
 * is not a fault of the record: it ends as soon as the competing command commits. It cannot be a
 * poison message, so it is retried with capped back-off for as long as it takes and never uses up
 * the retry budget that sends other failures to the dead-letter topic.
 *
 * <p>A refused fact of the venue ({@link VenueFactRefusedException}, SPEC-0135) is the opposite case:
 * it is not retried at all. Nor is a command held behind a dead-lettered one ({@link KeyHeldException},
 * SPEC-0149): it waits for an operator, on the dead-letter topic.
 */
final class CommandBackOffs {

    private CommandBackOffs() {}

    /** Exponential back-off capped at {@code maxIntervalMs}, with no limit on attempts. */
    static BackOff concurrencyBackOff(long initialIntervalMs, long maxIntervalMs) {
        ExponentialBackOff backOff = new ExponentialBackOff(Math.min(initialIntervalMs, maxIntervalMs), 2.0);
        backOff.setMaxInterval(maxIntervalMs);
        return backOff;
    }

    /**
     * The back-off for this failure: {@code noRetry} for a refused fact of the venue (SPEC-0135: the
     * same rules would refuse it again, so it is dead-lettered at once) and for a held command, the unbounded one for a
     * concurrency failure, otherwise null, which tells the error handler to use its bounded default.
     */
    static BackOff backOffFor(Exception failure, BackOff concurrency, BackOff noRetry) {
        if (keptRefusal(failure) != null || KeyHeldException.in(failure) != null) {
            return noRetry;
        }
        return ConcurrencyFailures.isConcurrencyFailure(failure) ? concurrency : null;
    }

    /** The kept refusal in the failure, wherever the container wrapped it; null when there is none. */
    static VenueFactRefusedException keptRefusal(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof VenueFactRefusedException kept) {
                return kept;
            }
            if (cause.getCause() == cause) {
                return null;
            }
        }
        return null;
    }
}
