package org.example.oms.service.lifecycle;

import org.example.common.model.CancelState;
import org.example.common.model.State;
import org.example.oms.model.Event;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * The lifecycle changes a market or a client can make to an existing order, each named after the
 * FIX message it models.
 *
 * <p>Each constant is one row of the rule table: the state it moves the order to ({@code null} when
 * only the cancel state changes), the cancel state it leaves behind ({@code null} for unchanged), the
 * event it records, whether the open quantity is closed out, and what happens to the order's
 * {@code rejectReason}. The preconditions live in
 * {@code ValidateLifecycleActionTask}, so the whole rule set reads in two places rather than four
 * processors.
 *
 * @see <a href="file:///oms-knowledge-base/domain/concepts/order-lifecycle.md">Order Lifecycle</a>
 */
@Getter
@RequiredArgsConstructor
public enum LifecycleAction {

    /**
     * ExecutionReport ExecType=0: the market acknowledged the order; UNACK → LIVE, and the market-ack
     * SLA is stamped (SPEC-0046: the acknowledgement runs through this pipeline like every other
     * lifecycle change).
     */
    ACCEPT(State.LIVE, null, Event.ACK, false, ReasonEffect.NONE),

    /** ExecutionReport ExecType=8: the market refused the order. */
    REJECT(State.REJ, null, Event.REJ, true, ReasonEffect.SET),

    /** ExecutionReport ExecType=4: the market cancelled the open quantity, asked for or not. */
    CANCEL(State.CXL, CancelState.CXL, Event.CXL, true, ReasonEffect.NONE),

    /** OrderCancelRequest (35=F): the client asks for the open quantity to be cancelled. */
    CANCEL_REQUEST(null, CancelState.PCXL, Event.CXL_REQUEST, false, ReasonEffect.CLEAR),

    /** OrderCancelReject (35=9): the market refused the cancel request; the order stays live. */
    CANCEL_REJECT(null, CancelState.REJ, Event.CXL_REJ, false, ReasonEffect.SET),

    /**
     * ExecutionReport ExecType=C: the order's time in force ran out, reported by the venue or by the
     * OMS's own expiry step. Nothing stays open; the cancel state is left as it was (SPEC-0029).
     */
    EXPIRE(State.EXP, null, Event.EXP, true, ReasonEffect.NONE),

    /**
     * Close the order: nothing more happens to it. An administrative close of a live order, or the
     * end-of-day close of a finished one, whose open quantity is already zero (SPEC-0029).
     */
    CLOSE(State.CLOSED, null, Event.CLOSE, true, ReasonEffect.NONE),

    /**
     * A cancel request on a client order (leg CLI) none of whose market orders is open: nothing to ask
     * a venue, so the client order is cancelled at once and never left pending (SPEC-0022). It replaces
     * CANCEL_REQUEST during validation; with an open market order the request is refused instead,
     * fanning it out being SPEC-0023.
     */
    CANCEL_CLIENT(State.CXL, CancelState.CXL, Event.CXL, true, ReasonEffect.CLEAR),

    /**
     * OrderCancelReplaceRequest (35=G): the order's quantity and/or price should change. cancelState
     * PMOD with the pending values ({@link ReplaceValues}); the venue confirms or refuses (SPEC-0023).
     */
    REPLACE_REQUEST(null, CancelState.PMOD, Event.REPLACE_REQUEST, false, ReasonEffect.CLEAR),

    /**
     * ExecutionReport ExecType=5: the venue replaced the order. Its pending values become its own,
     * leavesQty follows the new quantity, cancelState is cleared (SPEC-0023).
     */
    REPLACE(null, null, Event.REPLACE, false, ReasonEffect.NONE),

    /**
     * A replace a client order applies at once, no venue involved: a quantity its placed quantity
     * allows, or a price with no open market order (SPEC-0023). It replaces REPLACE_REQUEST during
     * validation.
     */
    REPLACE_CLIENT(null, null, Event.REPLACE, false, ReasonEffect.NONE),

    /**
     * OrderCancelReject (35=9, CxlRejResponseTo 2) on an order in PMOD: the venue refused the replace.
     * The pending values are dropped and the order keeps its values (SPEC-0023). It replaces
     * CANCEL_REJECT during validation.
     */
    REPLACE_REJECT(null, CancelState.REJ, Event.REPLACE_REJ, false, ReasonEffect.SET);

    /** Whether the action changes the order's quantity or price (a replace applied). */
    public boolean isReplace() {
        return this == REPLACE || this == REPLACE_CLIENT;
    }

    private final State targetState;
    private final CancelState resultingCancelState;
    private final Event event;
    private final boolean closesOpenQuantity;
    private final ReasonEffect reasonEffect;

    /**
     * What an action does to the order's {@code rejectReason}, the venue's latest refusal. The
     * client's {@code text} is never touched.
     */
    public enum ReasonEffect {
        /** Store the command's reason: the venue refused something. */
        SET,
        /** Clear it: a new request must not show why an earlier one was refused. */
        CLEAR,
        /** Leave it: a successful cancel is not an error; its reason stays in the event log. */
        NONE
    }
}
