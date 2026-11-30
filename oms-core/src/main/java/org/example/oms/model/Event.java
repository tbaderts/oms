package org.example.oms.model;

/**
 * The kinds of change recorded in an order's event log.
 *
 * <p>Persisted by name ({@code @Enumerated(EnumType.STRING)}), so values may be added freely;
 * existing values must not be renamed.
 */
public enum Event {
    /** Order created and accepted into the system. */
    NEW_ORDER,
    /** Order acknowledged by the market and moved to LIVE. */
    ACK,
    /** Execution applied, order partially filled. */
    PARTIAL_FILL,
    /** Execution applied, order fully filled. */
    FILL,
    /** Order cancelled. */
    CXL,
    /** Order rejected. */
    REJ,
    /** Client asked for the open quantity to be cancelled; cancelState is now PCXL. */
    CXL_REQUEST,
    /** Market refused a cancel request; cancelState is now REJ and the order stays live. */
    CXL_REJ,
    /** The order's time in force ran out; state EXP, nothing open (SPEC-0029). */
    EXP,
    /** The order was closed: nothing more happens to it; state CLOSED (SPEC-0029). */
    CLOSE,
    /**
     * An applied execution was busted (FIX ExecType H, trade cancel): it no longer counts, and the
     * order's quantities are reduced. {@code exec_id} names the execution (SPEC-0044).
     */
    EXEC_BUST,
    /**
     * An applied execution was corrected (FIX ExecType G): it no longer counts as reported, and a
     * replacing execution refers to it through {@code execRefId} (SPEC-0044).
     */
    EXEC_CORRECT,
    /** An operator cancelled an execution manually (whack); recorded like a bust (SPEC-0044). */
    EXEC_WHACK,
    /**
     * A market order was placed from this client order: placeQty grew by its orderQty. The event names
     * the market order's NEW_ORDER (SPEC-0022).
     */
    PLACE,
    /**
     * The venue rejected one of this client order's market orders: placeQty fell by its open quantity
     * (SPEC-0022).
     */
    CHILD_REJ,
    /**
     * One of this client order's market orders was cancelled: placeQty fell by its open quantity
     * (SPEC-0022).
     */
    CHILD_CXL,
    /**
     * One of this client order's market orders expired: placeQty fell by its open quantity (SPEC-0022).
     */
    CHILD_EXP,
    /** A replace was asked for: cancelState PMOD with pending values (SPEC-0023). */
    REPLACE_REQUEST,
    /** The order was replaced: its pending values, or the request's, are now its own (SPEC-0023). */
    REPLACE,
    /** A replace was refused: the pending values are dropped, cancelState REJ (SPEC-0023). */
    REPLACE_REJ,
    /** The venue refused the cancel of one of this client order's market orders (SPEC-0023). */
    CHILD_CXL_REJ,
    /**
     * One of this client order's market orders was replaced: placeQty changed by its orderQty change
     * (SPEC-0023).
     */
    CHILD_REPLACE,
    /** The venue refused the replace of one of this client order's market orders (SPEC-0023). */
    CHILD_REPLACE_REJ,
    /**
     * An execution of one of this client order's market orders was busted or whacked: cumQty, avgPx and
     * possibly placeQty and the state follow (SPEC-0030).
     */
    CHILD_EXEC_BUST,
    /** An execution of one of this client order's market orders was corrected (SPEC-0030). */
    CHILD_EXEC_CORRECT
}
