package org.example.simulator.engine;

import java.math.BigDecimal;
import java.time.Instant;

import org.example.common.model.msg.CancelState;

/**
 * The venue's view of one order. Only ever touched from the engine thread, so it needs no
 * synchronisation.
 */
final class SimOrder {

    final String orderId;
    /**
     * The transactTime of the new-order (UNACK) message that created this order, the time part of its
     * fills' execIds (SPEC-0087); may be null. A redelivered message carries the same value.
     */
    final Instant transactTime;
    BigDecimal cumQty = BigDecimal.ZERO;
    BigDecimal leavesQty = BigDecimal.ZERO;
    int fills;
    /** Nothing more will trade: filled, cancelled, rejected, or never accepted by this venue. */
    boolean done;
    /** The cancel state last seen from the OMS; a change into PCXL is a new cancel request. */
    CancelState lastCancelState;
    /** What the order trades, echoed on every fill (SPEC-0069). */
    Instrument instrument;
    /** The new-order message, which the accept, the fills and an IOC cancel answer (SPEC-0025). */
    Cause cause;

    SimOrder(String orderId, Instant transactTime) {
        this.orderId = orderId;
        this.transactTime = transactTime;
    }

    boolean isOpen() {
        return !done && leavesQty.signum() > 0;
    }
}
