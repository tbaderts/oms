package org.example.oms.service.execution;

import org.example.oms.model.Event;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * What a command does to one execution of an order (SPEC-0030): take it off (bust by the venue, whack
 * by an operator) or replace it with a correcting execution.
 */
@Getter
@RequiredArgsConstructor
public enum ExecutionLifecycleAction {
    BUST(Event.EXEC_BUST),
    WHACK(Event.EXEC_WHACK),
    CORRECT(Event.EXEC_CORRECT);

    /** Context key for the action. */
    public static final String KEY = "executionLifecycleAction";
    /** Context key for the execId of the execution taken off or corrected. */
    public static final String EXEC_ID = "targetExecId";
    /** Context key for that execution, as loaded by validation. */
    public static final String TARGET = "targetExecution";

    private final Event event;
}
