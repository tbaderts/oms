package org.omslab.core.service;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;

import org.omslab.common.orchestration.TaskExecutionException;
import org.omslab.common.orchestration.TaskOrchestrator.PipelineResult;
import org.omslab.common.orchestration.TaskResult;
import org.omslab.core.model.OrderTaskContext;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.QueryTimeoutException;

/**
 * SPEC-0027: a concurrency failure inside a pipeline task reaches the caller as itself. SPEC-0134: any
 * other exception reaches it as a {@link PipelineFaultException}; a refusal is left to the caller.
 */
class PipelineResultsTest {

    @Test
    void conflictWrappedByATaskIsRethrown() {
        OptimisticLockingFailureException conflict = new OptimisticLockingFailureException("order changed");
        PipelineResult result = failedWith(new TaskExecutionException("PublishExecutionEventTask", "failed", conflict));

        assertSame(conflict, assertThrows(OptimisticLockingFailureException.class,
                () -> PipelineResults.rethrowConcurrencyFailure(result)));
    }

    // Review: a deadlock between a fill and a lifecycle command's row lock is a retry too.
    @Test
    void lockFailureWrappedByATaskIsRethrown() {
        CannotAcquireLockException deadlock = new CannotAcquireLockException("deadlock detected");
        PipelineResult result = failedWith(new TaskExecutionException("PublishOrderEventTask", "failed", deadlock));

        assertSame(deadlock, assertThrows(ConcurrencyFailureException.class,
                () -> PipelineResults.rethrowConcurrencyFailure(result)));
    }

    // SPEC-0134: any other exception a task failed with is a fault, thrown on with its task and cause.
    @Test
    void faultIsThrownWithItsTaskAndCause() {
        QueryTimeoutException timeout = new QueryTimeoutException("statement cancelled");
        PipelineResult result = new PipelineResult(
                "ExecutionProcessingPipeline",
                List.of(TaskResult.success("ValidateExecutionTask"), TaskResult.failed("PersistExecutionTask", timeout)),
                false,
                Duration.ZERO);

        PipelineFaultException fault =
                assertThrows(PipelineFaultException.class, () -> PipelineResults.rollBackAndRethrowFault(result));

        assertSame(timeout, fault.getCause());
        assertEquals("ExecutionProcessingPipeline", fault.getPipelineName());
        assertEquals("PersistExecutionTask", fault.getTaskName());
        assertEquals("PersistExecutionTask of ExecutionProcessingPipeline failed: statement cancelled", fault.getMessage());
    }

    // A task's own TaskExecutionException (an invariant it guards) is a fault too.
    @Test
    void faultWrappedByATaskIsThrown() {
        TaskExecutionException invariant = new TaskExecutionException("UpdateOrderTask", "Missing calculated values in context");

        PipelineFaultException fault = assertThrows(
                PipelineFaultException.class, () -> PipelineResults.rollBackAndRethrowFault(failedWith(invariant)));

        assertSame(invariant, fault.getCause());
    }

    // A refusal is a result without an exception, or a duplicate command: left to the caller to answer.
    @Test
    void refusalsAreLeftToTheCaller() {
        PipelineResult refused = new PipelineResult(
                "test", List.of(TaskResult.failed("ValidateExecutionTask", "Order is not LIVE")), false, Duration.ZERO);
        assertDoesNotThrow(() -> PipelineResults.rollBackAndRethrowFault(refused));

        PipelineResult duplicate = failedWith(new DuplicateCommandException("ORD-1", "C-1"));
        assertDoesNotThrow(() -> PipelineResults.rollBackAndRethrowFault(duplicate));

        PipelineResult wrappedDuplicate = failedWith(new TaskExecutionException(
                "PublishExecutionEventTask", "failed", new DuplicateCommandException("ORD-1", "C-1")));
        assertDoesNotThrow(() -> PipelineResults.rollBackAndRethrowFault(wrappedDuplicate));
    }

    // A concurrency failure keeps its own path (409, unbounded retry): thrown as itself, not as a fault.
    @Test
    void concurrencyFailureIsThrownAsItselfNotAsAFault() {
        OptimisticLockingFailureException conflict = new OptimisticLockingFailureException("order changed");

        assertSame(conflict, assertThrows(OptimisticLockingFailureException.class,
                () -> PipelineResults.rollBackAndRethrowFault(failedWith(conflict))));
    }

    /** SPEC-0046: the dedup lookup marks the context; the constraint race arrives as an exception. */
    @Test
    void duplicateIsSeenOnTheContextOrInTheCauseChain() {
        OrderTaskContext marked = new OrderTaskContext();
        marked.markDuplicate("Duplicate command C-1 for order ORD-1");
        assertTrue(marked.isDuplicateCommand());
        assertFalse(marked.isValid(), "a duplicate is also a validation failure");
        PipelineResult refused = new PipelineResult(
                "test", List.of(TaskResult.failed("DeduplicateCommandTask", "dup")), false, Duration.ZERO);
        assertTrue(PipelineResults.isDuplicate(refused, marked));

        PipelineResult raced = failedWith(new TaskExecutionException(
                "PublishExecutionEventTask", "failed", new DuplicateCommandException("ORD-1", "C-1")));
        assertTrue(PipelineResults.isDuplicate(raced, new OrderTaskContext()));

        PipelineResult other = failedWith(new TaskExecutionException("UpdateOrderTask", "exceeds orderQty"));
        assertFalse(PipelineResults.isDuplicate(other, new OrderTaskContext()));
    }

    /**
     * SPEC-0205 AC-2: the unique key on the order the command names is a race of two copies; on another
     * order of the tree the id belongs to another command.
     */
    @Test
    void anIdOnAnotherOrderIsAConflict() {
        PipelineResult raced = failedWith(new TaskExecutionException(
                "RippleToParentTask", "failed", new DuplicateCommandException("ORD-1", "C-1")));

        ProcessorResult repeat = PipelineResults.refused(raced, new OrderTaskContext(), "ORD-1", "failed").build();
        assertTrue(repeat.isDuplicate());
        assertEquals(null, repeat.getConflict());
        assertEquals("Duplicate command C-1 for order ORD-1", repeat.getErrorMessage());

        ProcessorResult conflict = PipelineResults.refused(raced, new OrderTaskContext(), "ORD-2", "failed").build();
        assertFalse(conflict.isSuccess());
        assertFalse(conflict.isDuplicate());
        assertEquals("ORD-2", conflict.getOrderId());
        assertEquals("commandId C-1 was already used by another command on order ORD-1", conflict.getErrorMessage());
        assertEquals(new RepeatConflict("commandId", "C-1", conflict.getErrorMessage()), conflict.getConflict());
    }

    private static PipelineResult failedWith(Exception exception) {
        return new PipelineResult(
                "test", List.of(TaskResult.failed("task", exception)), false, Duration.ZERO);
    }
}
