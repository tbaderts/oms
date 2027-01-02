package org.omslab.simulator.engine;

import java.math.BigDecimal;
import java.time.Instant;

import org.omslab.common.model.msg.CancelState;
import org.omslab.common.model.msg.OrderMessage;
import org.omslab.common.model.simulator.VenueInstruction;
import org.omslab.common.model.simulator.VenueInstruction.FaultEnum;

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
    /** The client's name of the order, which an instruction gives (SPEC-0200); may be null. */
    final String sessionId;
    final String clOrdId;
    BigDecimal cumQty = BigDecimal.ZERO;
    BigDecimal leavesQty = BigDecimal.ZERO;
    int fills;
    /** Nothing more will trade: filled, cancelled, rejected, or never accepted by this venue. */
    boolean done;
    /** What goes wrong with the answer to this order (SPEC-0202), or null. */
    FaultEnum fault;
    /** An instruction delays the answer to this order (SPEC-0200), and that is still to come. */
    boolean waiting;
    /** The latest message that arrived while the order was waiting, or null; handled after the answer. */
    OrderMessage held;
    /** The cancel state last seen from the OMS; a change into PCXL is a new cancel request. */
    CancelState lastCancelState;
    /** What the order trades, echoed on every fill (SPEC-0069). */
    Instrument instrument;
    /** The new-order message, which the accept, the fills and an IOC cancel answer (SPEC-0025). */
    Cause cause;

    SimOrder(OrderMessage message) {
        this.orderId = message.getOrderId();
        this.transactTime = message.getTransactTime();
        this.sessionId = message.getSessionId();
        this.clOrdId = message.getClOrdId();
    }

    boolean isFor(VenueInstruction instruction) {
        return instruction.getSessionId().equals(sessionId) && instruction.getClOrdId().equals(clOrdId);
    }

    boolean isOpen() {
        return !done && leavesQty.signum() > 0;
    }
}
