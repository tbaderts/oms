package org.example.oms.service.limits;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;

/**
 * A circuit breaker in front of the price service (SPEC-0138). After {@code failureThreshold}
 * consecutive {@link ReferencePrice.Reason#UNAVAILABLE} answers it opens: for {@code openFor} every
 * caller gets {@code unavailable} at once, without a call, which the pre-trade rule refuses as it
 * refuses an outage. When the period is over the first caller makes one trial call; its success
 * closes the circuit, its failure opens it for another period, and callers during the trial are
 * refused rather than made to wait.
 *
 * <p>"No quote" is an answer, not a failure: it resets the count like a quote does. An exception
 * from the delegate is a failure, and is rethrown. A threshold of 0
 * switches the breaker off. The state is per instance.
 *
 * <p>Gauge {@value #GAUGE}: 1 while open (the trial included), 0 when closed. A WARN line when the
 * circuit opens or stays open after a failed trial, an INFO line when it closes.
 */
@Slf4j
public class CircuitBreakingReferencePriceSource implements ReferencePriceSource {

    public static final String GAUGE = "oms.pretrade.price_service.circuit_open";

    private enum Mode { CLOSED, OPEN, TRIAL }

    /** The breaker's state: consecutive failures while closed, the end of the period while open. */
    private record State(Mode mode, int failures, Instant openUntil) {
        static final State CLOSED = new State(Mode.CLOSED, 0, null);
    }

    private final ReferencePriceSource delegate;
    private final int failureThreshold;
    private final Duration openFor;
    private final Clock clock;
    private final AtomicReference<State> state = new AtomicReference<>(State.CLOSED);

    public CircuitBreakingReferencePriceSource(
            ReferencePriceSource delegate, int failureThreshold, Duration openFor, Clock clock, MeterRegistry registry) {
        this.delegate = delegate;
        this.failureThreshold = failureThreshold;
        this.openFor = openFor;
        this.clock = clock;
        Gauge.builder(GAUGE, this, breaker -> breaker.isOpen() ? 1 : 0)
                .description("1 while the circuit breaker in front of the price service is open, 0 when closed")
                .register(registry);
    }

    @Override
    public ReferencePrice lastPrice(String symbol) {
        if (failureThreshold <= 0) {
            return delegate.lastPrice(symbol);
        }
        State current = state.get();
        return switch (current.mode()) {
            case CLOSED -> closed(symbol);
            case TRIAL -> refused(symbol);
            case OPEN -> clock.instant().isBefore(current.openUntil()) || !state.compareAndSet(current, new State(Mode.TRIAL, 0, null))
                    ? refused(symbol)
                    : trial(symbol);
        };
    }

    /** Whether callers are refused without a call: open, or a trial call is under way. */
    public boolean isOpen() {
        return state.get().mode() != Mode.CLOSED;
    }

    private ReferencePrice closed(String symbol) {
        ReferencePrice answer;
        try {
            answer = delegate.lastPrice(symbol);
        } catch (RuntimeException e) {
            // The client answers rather than throws; an exception is a failure all the same (D8).
            failed();
            throw e;
        }
        if (answer.reason() != ReferencePrice.Reason.UNAVAILABLE) {
            state.updateAndGet(current -> current.mode() == Mode.CLOSED ? State.CLOSED : current);
        } else {
            failed();
        }
        return answer;
    }

    /** One more consecutive failure while closed; the one that reaches the threshold opens the circuit. */
    private void failed() {
        Instant until = clock.instant().plus(openFor);
        State before = state.getAndUpdate(current -> {
            if (current.mode() != Mode.CLOSED) {
                return current;
            }
            int failures = current.failures() + 1;
            return failures >= failureThreshold ? new State(Mode.OPEN, failures, until) : new State(Mode.CLOSED, failures, null);
        });
        if (before.mode() == Mode.CLOSED && before.failures() + 1 >= failureThreshold) {
            log.warn("Price service circuit opened after {} consecutive failures; MARKET orders are refused for {} ms",
                    before.failures() + 1, openFor.toMillis());
        }
    }

    /** The one call after the open period. Anything but an answer, an Error included, opens the circuit again (D8). */
    private ReferencePrice trial(String symbol) {
        boolean answered = false;
        try {
            ReferencePrice answer = delegate.lastPrice(symbol);
            answered = answer.reason() != ReferencePrice.Reason.UNAVAILABLE;
            return answer;
        } finally {
            if (answered) {
                state.set(State.CLOSED);
                log.info("Price service circuit closed: the trial call for {} succeeded", symbol);
            } else {
                reopen();
            }
        }
    }

    private void reopen() {
        state.set(new State(Mode.OPEN, failureThreshold, clock.instant().plus(openFor)));
        log.warn("Price service circuit stays open: the trial call failed; MARKET orders are refused for {} ms",
                openFor.toMillis());
    }

    private static ReferencePrice refused(String symbol) {
        log.debug("Price service circuit open: no call for {}", symbol);
        return ReferencePrice.unavailable();
    }
}
