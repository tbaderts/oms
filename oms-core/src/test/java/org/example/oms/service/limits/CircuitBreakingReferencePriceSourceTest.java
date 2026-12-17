package org.example.oms.service.limits;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/**
 * SPEC-0138: the circuit breaker in front of the price service. It opens after a number of
 * consecutive "unavailable" answers, refuses without a call while open, lets one trial call through
 * after the open period, and closes on its success. The clock is the test's.
 */
@ExtendWith(OutputCaptureExtension.class)
class CircuitBreakingReferencePriceSourceTest {

    private static final Duration OPEN_FOR = Duration.ofSeconds(30);
    private static final ReferencePrice QUOTE = ReferencePrice.quoted(new BigDecimal("170"));

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-17T10:00:00Z"));
    private final ScriptedSource delegate = new ScriptedSource();
    private SimpleMeterRegistry registry;
    private CircuitBreakingReferencePriceSource breaker;

    @BeforeEach
    void setUp() {
        registry = new SimpleMeterRegistry();
        breaker = new CircuitBreakingReferencePriceSource(delegate, 3, OPEN_FOR, clock, registry);
    }

    @Test
    void opensAfterTheThreshold(CapturedOutput output) {
        delegate.always(ReferencePrice.unavailable());

        for (int i = 0; i < 3; i++) {
            assertThat(breaker.lastPrice("AAPL").reason()).isEqualTo(ReferencePrice.Reason.UNAVAILABLE);
        }

        assertThat(delegate.calls.get()).isEqualTo(3);
        assertThat(gauge()).isEqualTo(1.0);
        assertThat(output.getOut()).contains("Price service circuit opened after 3 consecutive failures");
    }

    @Test
    void aSuccessResetsTheCount() {
        delegate.then(ReferencePrice.unavailable(), ReferencePrice.unavailable(), QUOTE, ReferencePrice.unavailable(), ReferencePrice.unavailable());

        for (int i = 0; i < 5; i++) {
            breaker.lastPrice("AAPL");
        }

        assertThat(gauge()).as("never three in a row").isEqualTo(0.0);
    }

    @Test
    void refusesWithoutACallWhileOpen() {
        open();
        int calls = delegate.calls.get();
        clock.advance(OPEN_FOR.minusSeconds(1));

        assertThat(breaker.lastPrice("AAPL").reason()).isEqualTo(ReferencePrice.Reason.UNAVAILABLE);
        assertThat(delegate.calls.get()).as("no call while open").isEqualTo(calls);
    }

    @Test
    void successfulTrialCloses(CapturedOutput output) {
        open();
        clock.advance(OPEN_FOR);
        delegate.always(QUOTE);

        assertThat(breaker.lastPrice("AAPL")).isEqualTo(QUOTE);
        assertThat(gauge()).isEqualTo(0.0);
        assertThat(output.getOut()).contains("Price service circuit closed");
        int calls = delegate.calls.get();
        breaker.lastPrice("MSFT");
        assertThat(delegate.calls.get()).as("calls normally again").isEqualTo(calls + 1);
    }

    @Test
    void failedTrialReopens(CapturedOutput output) {
        open();
        clock.advance(OPEN_FOR);
        int calls = delegate.calls.get();

        assertThat(breaker.lastPrice("AAPL").reason()).isEqualTo(ReferencePrice.Reason.UNAVAILABLE);
        assertThat(delegate.calls.get()).as("one trial call").isEqualTo(calls + 1);
        assertThat(gauge()).isEqualTo(1.0);
        assertThat(output.getOut()).contains("Price service circuit stays open");

        clock.advance(OPEN_FOR.minusSeconds(1));
        breaker.lastPrice("AAPL");
        assertThat(delegate.calls.get()).as("open for another period").isEqualTo(calls + 1);
    }

    @Test
    void callersDuringTheTrialAreRefused() throws Exception {
        open();
        clock.advance(OPEN_FOR);
        CountDownLatch inTrial = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        delegate.blockOnce(inTrial, release, QUOTE);
        ExecutorService trial = Executors.newSingleThreadExecutor();
        try {
            Future<ReferencePrice> trialAnswer = trial.submit(() -> breaker.lastPrice("AAPL"));
            assertThat(inTrial.await(5, TimeUnit.SECONDS)).isTrue();
            int calls = delegate.calls.get();

            assertThat(breaker.lastPrice("MSFT").reason()).as("refused during the trial").isEqualTo(ReferencePrice.Reason.UNAVAILABLE);
            assertThat(delegate.calls.get()).as("no second call").isEqualTo(calls);

            release.countDown();
            assertThat(trialAnswer.get(5, TimeUnit.SECONDS)).isEqualTo(QUOTE);
            assertThat(gauge()).isEqualTo(0.0);
        } finally {
            trial.shutdownNow();
        }
    }

    /** D8: an exception from the client counts as a failure and is rethrown. */
    @Test
    void anExceptionCountsAsAFailure() {
        delegate.throwing(new IllegalStateException("bug"));

        for (int i = 0; i < 3; i++) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> breaker.lastPrice("AAPL"))
                    .isInstanceOf(IllegalStateException.class);
        }

        assertThat(gauge()).isEqualTo(1.0);
    }

    /** D8: whatever ends the trial, an Error included, the circuit does not stay in its trial state. */
    @Test
    void anErrorInTheTrialReopens() {
        open();
        clock.advance(OPEN_FOR);
        delegate.throwing(new AssertionError("boom"));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> breaker.lastPrice("AAPL")).isInstanceOf(AssertionError.class);

        delegate.throwing(null);
        delegate.always(QUOTE);
        clock.advance(OPEN_FOR);
        assertThat(breaker.lastPrice("AAPL")).as("a new trial after the next period").isEqualTo(QUOTE);
        assertThat(gauge()).isEqualTo(0.0);
    }

    @Test
    void noQuoteIsNotAFailure() {
        delegate.always(ReferencePrice.noQuote());

        for (int i = 0; i < 10; i++) {
            assertThat(breaker.lastPrice("AAPL").reason()).isEqualTo(ReferencePrice.Reason.NO_QUOTE);
        }

        assertThat(delegate.calls.get()).isEqualTo(10);
        assertThat(gauge()).isEqualTo(0.0);
    }

    @Test
    void noThresholdNoBreaker() {
        var off = new CircuitBreakingReferencePriceSource(delegate, 0, OPEN_FOR, clock, new SimpleMeterRegistry());
        delegate.always(ReferencePrice.unavailable());

        for (int i = 0; i < 10; i++) {
            off.lastPrice("AAPL");
        }

        assertThat(delegate.calls.get()).as("every call reaches the price service").isEqualTo(10);
    }

    // -- helpers --

    private void open() {
        delegate.always(ReferencePrice.unavailable());
        for (int i = 0; i < 3; i++) {
            breaker.lastPrice("AAPL");
        }
        assertThat(gauge()).isEqualTo(1.0);
    }

    private double gauge() {
        return registry.get(CircuitBreakingReferencePriceSource.GAUGE).gauge().value();
    }

    /** A price source whose answers the test sets, counting its calls. */
    private static final class ScriptedSource implements ReferencePriceSource {
        final AtomicInteger calls = new AtomicInteger();
        private final Deque<ReferencePrice> next = new ArrayDeque<>();
        private volatile ReferencePrice always = QUOTE;
        private volatile CountDownLatch entered;
        private volatile CountDownLatch release;
        private volatile Throwable throwing;

        @Override
        public ReferencePrice lastPrice(String symbol) {
            calls.incrementAndGet();
            Throwable failure = throwing;
            if (failure instanceof RuntimeException e) {
                throw e;
            }
            if (failure instanceof Error e) {
                throw e;
            }
            CountDownLatch block = release;
            if (block != null) {
                release = null;
                entered.countDown();
                try {
                    block.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            synchronized (next) {
                return next.isEmpty() ? always : next.poll();
            }
        }

        void always(ReferencePrice answer) {
            always = answer;
        }

        void throwing(Throwable failure) {
            throwing = failure;
        }

        void then(ReferencePrice... answers) {
            synchronized (next) {
                next.addAll(java.util.List.of(answers));
            }
        }

        void blockOnce(CountDownLatch entered, CountDownLatch release, ReferencePrice answer) {
            this.entered = entered;
            this.release = release;
            this.always = answer;
        }
    }

    private static final class MutableClock extends Clock {
        private volatile Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration by) {
            now = now.plus(by);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
