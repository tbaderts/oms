package org.example.oms.service.execution.tasks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import org.example.common.model.Execution;
import org.example.common.model.Order;
import org.example.common.model.State;
import org.example.common.orchestration.TaskResult;
import org.example.oms.model.OrderTaskContext;
import org.example.oms.repository.ExecutionRepository;
import org.junit.jupiter.api.Test;

/**
 * SPEC-0135 AC-4: a fill whose {@code (orderId, execId)} is stored is a repeat, whatever the order's
 * state is by now, and is refused as one before anything else is checked.
 */
class DeduplicateExecutionTaskTest {

    private final ExecutionRepository executions = mock(ExecutionRepository.class);
    private final DeduplicateExecutionTask task = new DeduplicateExecutionTask(executions);

    @Test
    void refusesAStoredExecIdAsAlreadyApplied() throws Exception {
        when(executions.existsByOrderIdAndExecId("ORD-1", "E-1")).thenReturn(true);
        // FILLED by the first delivery: the state check would refuse it for another reason.
        OrderTaskContext context = context(State.FILLED, "ORD-1", "E-1");

        TaskResult result = task.execute(context);

        assertTrue(result.isFailed());
        assertEquals("Execution already applied: orderId=ORD-1, execId=E-1", result.getMessage());
        assertEquals("Execution already applied: orderId=ORD-1, execId=E-1", context.getErrorMessage());
        assertTrue(context.isAlreadyApplied());
        assertFalse(context.isDuplicateCommand(), "not a duplicate commandId: REST still answers 400 (SPEC-0145)");
    }

    @Test
    void letsANewExecIdThrough() throws Exception {
        when(executions.existsByOrderIdAndExecId(any(), any())).thenReturn(false);
        OrderTaskContext context = context(State.LIVE, "ORD-1", "E-2");

        assertTrue(task.execute(context).isSuccess());

        verify(executions).existsByOrderIdAndExecId("ORD-1", "E-2");
        assertFalse(context.isAlreadyApplied());
        assertTrue(context.isValid());
    }

    /** ValidateExecutionTask names the missing field; this task has nothing to look up. */
    @Test
    void skipsAFillWithoutOrderIdOrExecId() throws Exception {
        assertTrue(task.execute(context(State.LIVE, "ORD-1", null)).isSuccess());
        assertTrue(task.execute(context(State.LIVE, "ORD-1", " ")).isSuccess());
        assertTrue(task.execute(context(State.LIVE, null, "E-1")).isSuccess());

        verifyNoInteractions(executions);
    }

    private static OrderTaskContext context(State state, String orderId, String execId) {
        OrderTaskContext context = new OrderTaskContext(Order.builder().orderId("ORD-1").state(state).build());
        context.setExecution(Execution.builder().orderId(orderId).execId(execId).build());
        return context;
    }
}
