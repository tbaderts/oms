package org.omslab.core.service.execution.tasks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.Optional;

import org.omslab.common.model.Execution;
import org.omslab.common.model.Order;
import org.omslab.common.model.State;
import org.omslab.common.orchestration.TaskResult;
import org.omslab.core.model.OrderTaskContext;
import org.omslab.core.repository.ExecutionRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.omslab.core.service.RepeatConflict;

/**
 * SPEC-0135 AC-4: a fill whose {@code (orderId, execId)} is stored is a repeat, whatever the order's
 * state is by now, and is refused as one before anything else is checked.
 */
class DeduplicateExecutionTaskTest {

    private final ExecutionRepository executions = mock(ExecutionRepository.class);
    private final DeduplicateExecutionTask task = new DeduplicateExecutionTask(executions);

    @Test
    void refusesAStoredExecIdAsAlreadyApplied() throws Exception {
        stored("50", "170");
        // FILLED by the first delivery: the state check would refuse it for another reason.
        OrderTaskContext context = context(State.FILLED, "ORD-1", "E-1", "50", "170");

        TaskResult result = task.execute(context);

        assertTrue(result.isFailed());
        assertEquals("Execution already applied: orderId=ORD-1, execId=E-1", result.getMessage());
        assertEquals("Execution already applied: orderId=ORD-1, execId=E-1", context.getErrorMessage());
        assertTrue(context.isAlreadyApplied());
        assertFalse(context.isDuplicateCommand(), "not a duplicate commandId");
    }

    /** SPEC-0205 AC-3. */
    @Test
    void refusesTheSameFillAtAnotherScaleAsAlreadyApplied() throws Exception {
        stored("50.00000000", "170.00000000");
        OrderTaskContext context = context(State.LIVE, "ORD-1", "E-1", "50", "170.0");

        assertTrue(task.execute(context).isFailed());

        assertTrue(context.isAlreadyApplied());
        assertNull(context.getConflict());
    }

    /** SPEC-0205 AC-1: not a repeat, and the reason names both values. A missing value differs from a stored one. */
    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {
        "60, 170, lastQty 50 -> 60",
        "50, 171.5, lastPx 170 -> 171.5",
        "60, 171, 'lastQty 50 -> 60, lastPx 170 -> 171'",
        "-, 170, lastQty 50 -> none",
        "50, -, lastPx 170 -> none"})
    void refusesAnotherQuantityOrPriceAsAConflict(String lastQty, String lastPx, String difference) throws Exception {
        stored("50.00000000", "170.00000000");
        OrderTaskContext context = context(State.LIVE, "ORD-1", "E-1", lastQty, lastPx);

        TaskResult result = task.execute(context);

        String reason = "execId E-1 was already applied to order ORD-1 with other content: " + difference;
        assertTrue(result.isFailed());
        assertEquals(reason, result.getMessage());
        assertEquals(new RepeatConflict("execId", "E-1", reason), context.getConflict());
        assertEquals(reason, context.getErrorMessage());
        assertFalse(context.isAlreadyApplied());
        assertFalse(context.isDuplicateCommand());
    }

    @Test
    void letsANewExecIdThrough() throws Exception {
        when(executions.findByOrderIdAndExecId(any(), any())).thenReturn(Optional.empty());
        OrderTaskContext context = context(State.LIVE, "ORD-1", "E-2");

        assertTrue(task.execute(context).isSuccess());

        verify(executions).findByOrderIdAndExecId("ORD-1", "E-2");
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

    private void stored(String lastQty, String lastPx) {
        when(executions.findByOrderIdAndExecId("ORD-1", "E-1")).thenReturn(Optional.of(Execution.builder()
                .orderId("ORD-1").execId("E-1").lastQty(new BigDecimal(lastQty)).lastPx(new BigDecimal(lastPx)).build()));
    }

    private static OrderTaskContext context(State state, String orderId, String execId) {
        return context(state, orderId, execId, "50", "170");
    }

    private static OrderTaskContext context(State state, String orderId, String execId, String lastQty, String lastPx) {
        OrderTaskContext context = new OrderTaskContext(Order.builder().orderId("ORD-1").state(state).build());
        context.setExecution(Execution.builder().orderId(orderId).execId(execId)
                .lastQty(lastQty == null ? null : new BigDecimal(lastQty))
                .lastPx(lastPx == null ? null : new BigDecimal(lastPx)).build());
        return context;
    }
}
