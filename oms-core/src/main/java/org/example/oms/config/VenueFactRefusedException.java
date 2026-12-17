package org.example.oms.config;

import lombok.Getter;

/**
 * A command that reports a fact of the venue (a fill, an accept, a cancel, …) was refused by the
 * business rules and is kept for an operator (SPEC-0135).
 *
 * <p>The fact happened whether or not the OMS can apply it, so acknowledging the record would lose
 * it. {@link CommandListener} throws this after the dispatch has returned: the command's transaction
 * is over and its {@code REFUSED} command-log row is written. The command error handler does not
 * retry it, because the same rules would refuse it again, and writes the record to the command
 * dead-letter topic, where an operator redrives it once the cause is gone, or books it.
 *
 * <p>It has no cause, so it is the root cause the dead-letter counter is tagged with.
 */
@Getter
public class VenueFactRefusedException extends RuntimeException {

    private final String type;
    private final String orderId;
    private final String commandId;
    private final String reason;

    public VenueFactRefusedException(String type, String orderId, String commandId, String reason) {
        super(type + " refused: " + reason);
        this.type = type;
        this.orderId = orderId;
        this.commandId = commandId;
        this.reason = reason;
    }
}
