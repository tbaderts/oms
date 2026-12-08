package org.example.oms.integration;

import java.time.Duration;
import java.util.function.BooleanSupplier;

/**
 * The one way integration tests wait (SPEC-0113): poll a condition every {@link TestWindows#POLL_STEP}.
 * A positive wait returns as soon as its condition holds; a negative window is watched for its whole
 * length and fails as soon as its condition breaks. Neither is ever a plain sleep.
 */
final class Await {

    private Await() {}

    /** Polls until the condition holds; fails naming the condition and the deadline. */
    static void until(String what, Duration within, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + within.toNanos();
        while (System.nanoTime() - deadline < 0) {
            if (condition.getAsBoolean()) {
                return;
            }
            pause();
        }
        // One last look: a slow evaluation that straddled the deadline must not fail a condition that holds.
        if (condition.getAsBoolean()) {
            return;
        }
        throw new AssertionError("Timed out after " + within + " waiting for: " + what);
    }

    /** Watches that the condition holds for the whole window; fails at once when it breaks. */
    static void holdsFor(String what, Duration window, BooleanSupplier stillTrue) throws InterruptedException {
        long start = System.nanoTime();
        long end = start + window.toNanos();
        do {
            if (!stillTrue.getAsBoolean()) {
                Duration elapsed = Duration.ofNanos(System.nanoTime() - start);
                throw new AssertionError("Stopped holding after " + elapsed + " of the " + window + " window: " + what);
            }
            pause();
        } while (System.nanoTime() - end < 0);
        if (!stillTrue.getAsBoolean()) {
            throw new AssertionError("Stopped holding at the end of the " + window + " window: " + what);
        }
    }

    private static void pause() throws InterruptedException {
        Thread.sleep(TestWindows.POLL_STEP.toMillis());
    }
}
