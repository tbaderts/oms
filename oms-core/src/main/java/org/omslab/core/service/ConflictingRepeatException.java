package org.omslab.core.service;

import lombok.Getter;

/**
 * A command that reuses an id of the order with other content (SPEC-0205). Raised at the REST edge,
 * which answers it with 409 ({@code urn:oms:error:conflicting-repeat}): unlike a
 * {@link DuplicateCommandException}, the command was never applied.
 */
@Getter
public class ConflictingRepeatException extends RuntimeException {

    private final String orderId;
    private final RepeatConflict conflict;

    public ConflictingRepeatException(String orderId, RepeatConflict conflict) {
        super(conflict.reason());
        this.orderId = orderId;
        this.conflict = conflict;
    }
}
