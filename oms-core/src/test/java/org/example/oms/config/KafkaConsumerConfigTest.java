package org.example.oms.config;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.example.oms.service.command.ConcurrencyFailures;
import org.example.oms.service.command.KeyHeldException;
import org.example.oms.service.command.RecordPosition;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.kafka.listener.ListenerExecutionFailedException;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.BackOffExecution;

/**
 * SPEC-0048 AC-2: a concurrency failure is retried with capped back-off and never runs out of
 * attempts, so it cannot reach the dead-letter topic; every other failure keeps the bounded budget.
 */
class KafkaConsumerConfigTest {

    private final BackOff concurrency = CommandBackOffs.concurrencyBackOff(500, 5_000);
    private final BackOff noRetry = new org.springframework.util.backoff.FixedBackOff(0, 0);

    /**
     * SPEC-0135 AC-3: a refused fact of the venue is dead-lettered at once. The same rules would
     * refuse it again, so it gets the no-retry back-off, found through the container's wrapper.
     */
    @Test
    void keptRefusalIsNotRetried() {
        VenueFactRefusedException kept =
                new VenueFactRefusedException("ExecutionCreateCmd", "ORD-1", "C-1", "Order must be in LIVE state");
        Exception wrapped = new ListenerExecutionFailedException("listener failed", kept);

        assertSame(kept, CommandBackOffs.keptRefusal(wrapped));
        assertSame(kept, CommandBackOffs.keptRefusal(kept));
        assertSame(noRetry, CommandBackOffs.backOffFor(wrapped, concurrency, noRetry));
        assertSame(BackOffExecution.STOP, noRetry.start().nextBackOff(), "no attempt after the first");
        assertNull(CommandBackOffs.keptRefusal(
                new ListenerExecutionFailedException("listener failed", new IllegalStateException("database down"))));
        assertFalse(ConcurrencyFailures.isConcurrencyFailure(wrapped));
    }

    @Test
    void concurrencyFailureHasUnboundedBackOff() {
        Exception wrapped = new ListenerExecutionFailedException(
                "listener failed", new OptimisticLockingFailureException("order changed"));

        assertTrue(ConcurrencyFailures.isConcurrencyFailure(wrapped));
        assertTrue(ConcurrencyFailures.isConcurrencyFailure(new CannotAcquireLockException("deadlock detected")));
        assertSame(concurrency, CommandBackOffs.backOffFor(wrapped, concurrency, noRetry));

        BackOffExecution execution = concurrency.start();
        for (int attempt = 0; attempt < 500; attempt++) {
            long interval = execution.nextBackOff();
            assertNotEquals(BackOffExecution.STOP, interval, "never stops, attempt " + attempt);
            assertTrue(interval <= 5_000, "capped at 5 s: " + interval);
        }
    }

    @Test
    void otherFailuresKeepTheBudget() {
        Exception other = new ListenerExecutionFailedException("listener failed", new IllegalStateException("database down"));

        assertFalse(ConcurrencyFailures.isConcurrencyFailure(other));
        assertNull(CommandBackOffs.backOffFor(other, concurrency, noRetry), "null: the handler's bounded default applies");
    }

    /** SPEC-0149 AC-2: a held command waits for an operator, so it is dead-lettered without a retry. */
    @Test
    void aHeldKeyIsNotRetried() {
        KeyHeldException held = new KeyHeldException("ORD-1", new RecordPosition("commands", 2, 7L));
        Exception wrapped = new ListenerExecutionFailedException("listener failed", held);

        assertSame(held, KeyHeldException.in(wrapped));
        assertSame(noRetry, CommandBackOffs.backOffFor(wrapped, concurrency, noRetry));
        assertNull(KeyHeldException.in(new ListenerExecutionFailedException("listener failed", new IllegalStateException("down"))));
    }
}
