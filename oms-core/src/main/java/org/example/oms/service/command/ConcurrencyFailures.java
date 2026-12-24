package org.example.oms.service.command;

import org.springframework.dao.ConcurrencyFailureException;

/**
 * Recognizes a concurrency failure: a lost race for the order's next version, a lock timeout or a
 * deadlock. It is not a fault of the command, which is retried (SPEC-0048) and logged at WARN
 * (SPEC-0141).
 */
public final class ConcurrencyFailures {

    private ConcurrencyFailures() {}

    /** Whether the failure, wherever it was wrapped, is a concurrency failure. */
    public static boolean isConcurrencyFailure(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof ConcurrencyFailureException) {
                return true;
            }
            if (cause.getCause() == cause) {
                return false;
            }
        }
        return false;
    }
}
