package org.example.oms.integration;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

/** SPEC-0113 AC-7: a wait that runs past its deadline says what it waited for and for how long. */
class AwaitTest {

    @Test
    void untilNamesTheConditionAndTheDeadline() {
        AssertionError failure = assertThrows(AssertionError.class,
                () -> Await.until("the never-true condition", Duration.ofMillis(300), () -> false));
        assertTrue(failure.getMessage().contains("the never-true condition"), failure.getMessage());
        assertTrue(failure.getMessage().contains("PT0.3S"), failure.getMessage());
    }

    @Test
    void untilReturnsAsSoonAsTheConditionHolds() {
        AtomicInteger calls = new AtomicInteger();
        assertDoesNotThrow(() -> Await.until("the third check", Duration.ofSeconds(30), () -> calls.incrementAndGet() >= 3));
        assertTrue(calls.get() == 3, "checked until it held, then stopped: " + calls.get());
    }

    @Test
    void holdsForNamesTheConditionAndTheWindow() {
        AtomicInteger calls = new AtomicInteger();
        AssertionError failure = assertThrows(AssertionError.class,
                () -> Await.holdsFor("the condition that breaks", Duration.ofSeconds(5), () -> calls.incrementAndGet() < 3));
        assertTrue(failure.getMessage().contains("the condition that breaks"), failure.getMessage());
        assertTrue(failure.getMessage().contains("PT5S"), failure.getMessage());
    }

    @Test
    void holdsForPassesWhenTheConditionHoldsForTheWholeWindow() {
        assertDoesNotThrow(() -> Await.holdsFor("always true", Duration.ofMillis(300), () -> true));
    }
}
