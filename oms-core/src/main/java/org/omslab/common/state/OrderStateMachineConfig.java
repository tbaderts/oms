package org.omslab.common.state;

import org.omslab.common.model.State;

/**
 * The order state machine the OMS runs (SPEC-0029).
 *
 * <p>The product configuration, a market order's: the full lifecycle with acknowledgement, expiry and close.
 *
 * <pre>
 * NEW    → UNACK
 * UNACK  → LIVE, REJ, EXP
 * LIVE   → FILLED, CXL, REJ, EXP, CLOSED
 * FILLED → LIVE   (a bust that reopens quantity, SPEC-0044)
 * FILLED, CXL, REJ, EXP → CLOSED
 * CLOSED   (terminal)
 * </pre>
 *
 * <p>CLOSED means the state does not change again (a bust or correction still adjusts the quantities):
 * an administrative close of a live order, or the end-of-day close of a finished one. It is the only
 * terminal state. EXP is reached when the time in force runs out, from the venue or from the OMS's own
 * expiry step.
 *
 * <p>Processors obtain the machine through {@link OrderStateMachines}, which chooses the configuration by
 * the order's leg: {@link #product()} for a market order, {@link #client()} for a client order (SPEC-0022).
 *
 * @see <a href="file:///oms-knowledge-base/domain/concepts/order-lifecycle.md">Order Lifecycle</a>
 */
public final class OrderStateMachineConfig {

    private OrderStateMachineConfig() {
        // Utility class
    }

    /** The product configuration. */
    public static StateMachineConfig<State> product() {
        return StateMachineConfig.builder(State.class)
                .addInitialState(State.NEW)
                .addTransition(State.NEW, State.UNACK)
                .addTransitions(State.UNACK, State.LIVE, State.REJ, State.EXP)
                .addTransitions(State.LIVE, State.FILLED, State.CXL, State.REJ, State.EXP, State.CLOSED)
                // A bust that reopens quantity moves a filled order back to LIVE (SPEC-0044).
                .addTransitions(State.FILLED, State.LIVE, State.CLOSED)
                .addTransition(State.CXL, State.CLOSED)
                .addTransition(State.REJ, State.CLOSED)
                .addTransition(State.EXP, State.CLOSED)
                .addTerminalState(State.CLOSED)
                .build();
    }

    /** A state machine with the product configuration. */
    public static StateMachine<State> createProduct() {
        return new StateMachine<>(product());
    }

    /**
     * The client order configuration (leg CLI, SPEC-0022). A client order is never sent anywhere, so
     * it is LIVE as soon as the OMS accepts it; its market orders go to the venue. It is FILLED when
     * its market orders' fills cover it, and it never goes REJ because of them.
     */
    public static StateMachineConfig<State> client() {
        return StateMachineConfig.builder(State.class)
                .addInitialState(State.NEW)
                .addTransition(State.NEW, State.LIVE)
                .addTransitions(State.LIVE, State.FILLED, State.CXL, State.EXP, State.CLOSED)
                // Kept for busts of a market order's fill (SPEC-0030).
                .addTransitions(State.FILLED, State.LIVE, State.CLOSED)
                .addTransition(State.CXL, State.CLOSED)
                .addTransition(State.EXP, State.CLOSED)
                .addTerminalState(State.CLOSED)
                .build();
    }

    /** A state machine with the client order configuration. */
    public static StateMachine<State> createClient() {
        return new StateMachine<>(client());
    }
}
