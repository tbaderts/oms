package org.omslab.core.service.instrument;

/** The price service gave no usable answer to a request for its instrument listing (SPEC-0182). */
public class InstrumentListingUnavailableException extends RuntimeException {

    public InstrumentListingUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
