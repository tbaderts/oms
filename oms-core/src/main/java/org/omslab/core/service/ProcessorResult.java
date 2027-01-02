package org.omslab.core.service;

import org.omslab.common.model.Execution;
import org.omslab.common.model.Order;

import lombok.Builder;
import lombok.Value;

/**
 * What a command processor did with one command: the one result type all five command processors
 * return (SPEC-0108), so every caller reads it the same way.
 */
@Value
@Builder
public class ProcessorResult {

    /** The command was applied; false for every refusal. */
    boolean success;

    /** Refused because the order already applied the command's commandId (SPEC-0046). */
    boolean duplicate;

    /** Refused because the fill's {@code (orderId, execId)} is already stored: a repeat (SPEC-0135). */
    boolean alreadyApplied;

    /** Refused because it reuses an id with other content: no repeat (SPEC-0205). Null otherwise. */
    RepeatConflict conflict;

    /** Refused because the order the command names does not exist (placement answers 404, SPEC-0022). */
    boolean notFound;

    /** The order the command addresses. Applied create: the new order. Refused create: null. */
    String orderId;

    /**
     * The id the API reports: the new order (create), the market order (place), the execution
     * (fill, bust, whack; for a correction the correcting execution) or the order (order lifecycle).
     */
    String resultId;

    /** The version of the event the command appended, when applied. */
    Long orderVersion;

    /** Why it was refused; null when applied. */
    String errorMessage;

    /** The lifecycle action applied ({@code LifecycleAction} or {@code ExecutionLifecycleAction}); null otherwise. */
    Enum<?> action;

    /** The order after the command, as saved (place: the client order), when applied; null otherwise. */
    Order order;

    /** The execution recorded, for a fill; null otherwise. */
    Execution execution;
}
