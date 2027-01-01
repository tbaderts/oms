package org.omslab.simulator.api;

/** An instruction came after its order, which the venue has answered or is answering (SPEC-0200). */
class OrderAlreadyReceivedException extends RuntimeException {

    OrderAlreadyReceivedException() {
        super("The venue has already received this order");
    }
}
