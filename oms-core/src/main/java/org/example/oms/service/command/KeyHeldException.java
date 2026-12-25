package org.example.oms.service.command;

import lombok.Getter;

/**
 * A command was not applied because its order's tree is held behind a dead-lettered command
 * (SPEC-0149). Nothing is wrong with the command: applied now it would run ahead of the earlier one.
 *
 * <p>Over Kafka it is dead-lettered at once, behind the one it waits for; over REST it is answered
 * 409; a scheduled job skips the order until its next run.
 */
@Getter
public class KeyHeldException extends RuntimeException {

    /** The order the command names; null when it names none and its record's key is held. */
    private final String orderId;
    /** The earliest dead-lettered command of the tree, by its position in the command topic. */
    private final transient RecordPosition heldBehind;

    public KeyHeldException(String orderId, RecordPosition heldBehind) {
        super((orderId != null ? "Order " + orderId : "The command's key")
                + " is held behind a dead-lettered command (" + heldBehind + ")");
        this.orderId = orderId;
        this.heldBehind = heldBehind;
    }

    /** What the command log says of a held command. */
    public String reason() {
        return "Held behind " + heldBehind;
    }

    /** The held refusal in the failure, wherever the container wrapped it; null when there is none. */
    public static KeyHeldException in(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof KeyHeldException held) {
                return held;
            }
            if (cause.getCause() == cause) {
                return null;
            }
        }
        return null;
    }
}
