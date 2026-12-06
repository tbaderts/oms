package org.example.oms.admin;

/**
 * An operator asked to redrive an outbox message that is not parked: it is pending, held behind a
 * parked message, or was already redriven (SPEC-0099). The command API answers 409
 * {@code urn:oms:error:not-parked}; nothing was changed.
 */
public class OutboxNotParkedException extends RuntimeException {

    public OutboxNotParkedException(String message) {
        super(message);
    }
}
