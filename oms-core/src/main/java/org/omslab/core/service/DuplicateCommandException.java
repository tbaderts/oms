package org.omslab.core.service;

import lombok.Getter;

/**
 * A command the order has already applied, by its commandId (SPEC-0046) or, for a fill, by its
 * execId (SPEC-0145).
 *
 * <p>It is a refusal, not a fault: the command changed nothing, and retrying it can never succeed.
 * REST answers it with 409 ({@code urn:oms:error:duplicate-command}); the Kafka listener
 * acknowledges it. Raised by the appender when the unique {@code (order_id, command_id)} catches a
 * race the dedup lookup could not see, and at the REST edge for a refusal the lookup marked as a
 * duplicate. When it names another order than the command does, {@link PipelineResults#refused} makes it a
 * {@link RepeatConflict} (SPEC-0205).
 */
@Getter
public class DuplicateCommandException extends RuntimeException {

    private final String orderId;

    /** The command's id; null when it had none. */
    private final String commandId;

    /** What was applied before, when it is not the commandId: a fill's execId. Null otherwise. */
    private final String detail;

    public DuplicateCommandException(String orderId, String commandId) {
        this(orderId, commandId, null, null);
    }

    public DuplicateCommandException(String orderId, String commandId, String detail) {
        this(orderId, commandId, detail, null);
    }

    public DuplicateCommandException(String orderId, String commandId, Throwable cause) {
        this(orderId, commandId, null, cause);
    }

    private DuplicateCommandException(String orderId, String commandId, String detail, Throwable cause) {
        super(detail != null ? detail : "Duplicate command " + commandId + " for order " + orderId, cause);
        this.orderId = orderId;
        this.commandId = commandId;
        this.detail = detail;
    }
}
