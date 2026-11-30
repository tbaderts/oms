package org.example.oms.service.execution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.Optional;

import org.example.common.model.Execution;
import org.example.common.model.ExecutionStatus;
import org.example.common.model.Order;
import org.example.common.model.State;
import org.example.common.orchestration.TaskResult;
import org.example.oms.model.OrderTaskContext;
import org.example.oms.repository.ExecutionRepository;
import org.example.oms.service.execution.tasks.ValidateExecutionLifecycleTask;
import org.junit.jupiter.api.Test;

/** SPEC-0030 AC-6: what makes a bust, whack or correction a refusal, before anything is written. */
class ValidateExecutionLifecycleTaskTest {

    private final ExecutionRepository executions = mock(ExecutionRepository.class);
    private final ValidateExecutionLifecycleTask task = new ValidateExecutionLifecycleTask(executions);

    /** S: 1000, cumQty 500; E1 300 APPLIED. */
    private final Order order = Order.builder().orderId("S").orderQty(new BigDecimal("1000"))
            .cumQty(new BigDecimal("500")).leavesQty(new BigDecimal("500")).state(State.LIVE).build();

    private Execution e1(ExecutionStatus status) {
        return Execution.builder().orderId("S").execId("E1").lastQty(new BigDecimal("300"))
                .lastPx(new BigDecimal("170")).status(status).build();
    }

    private OrderTaskContext context(ExecutionLifecycleAction action, ExecutionCorrection correction) {
        OrderTaskContext context = new OrderTaskContext(order);
        context.put(ExecutionLifecycleAction.KEY, action);
        context.put(ExecutionLifecycleAction.EXEC_ID, "E1");
        if (correction != null) {
            context.put(ExecutionCorrection.KEY, correction);
        }
        return context;
    }

    private static ExecutionCorrection correction(String execId, String qty, String px) {
        return new ExecutionCorrection(execId, qty == null ? null : new BigDecimal(qty), px == null ? null : new BigDecimal(px), null);
    }

    private void assertRefused(OrderTaskContext context, String reasonPart) {
        TaskResult result = task.execute(context);
        assertTrue(result.isFailed(), result.getMessage());
        assertFalse(context.isValid());
        assertTrue(context.getErrorMessage().contains(reasonPart), context.getErrorMessage());
    }

    @Test
    void anAppliedExecutionMayBeBustedWhackedOrCorrected() {
        when(executions.findByOrderIdAndExecId("S", "E1")).thenReturn(Optional.of(e1(ExecutionStatus.APPLIED)));

        for (ExecutionLifecycleAction action : new ExecutionLifecycleAction[] {ExecutionLifecycleAction.BUST, ExecutionLifecycleAction.WHACK}) {
            OrderTaskContext context = context(action, null);
            assertTrue(task.execute(context).isSuccess(), action.name());
            assertEquals("E1", context.<Execution>get(ExecutionLifecycleAction.TARGET).orElseThrow().getExecId());
        }
        assertTrue(task.execute(context(ExecutionLifecycleAction.CORRECT, correction("E1-C", "250", "171"))).isSuccess());
    }

    @Test
    void unknownExecutionIsRefused() {
        when(executions.findByOrderIdAndExecId("S", "E1")).thenReturn(Optional.empty());

        assertRefused(context(ExecutionLifecycleAction.BUST, null), "No execution E1 on order S");
    }

    @Test
    void anExecutionNoLongerAppliedIsRefused() {
        for (ExecutionStatus status : new ExecutionStatus[] {ExecutionStatus.BUSTED, ExecutionStatus.CORRECTED}) {
            when(executions.findByOrderIdAndExecId("S", "E1")).thenReturn(Optional.of(e1(status)));
            assertRefused(context(ExecutionLifecycleAction.BUST, null), "in status " + status);
            assertRefused(context(ExecutionLifecycleAction.WHACK, null), "in status " + status);
            assertRefused(context(ExecutionLifecycleAction.CORRECT, correction("E1-C", "250", "171")), "in status " + status);
        }
    }

    @Test
    void anUnsoundCorrectionIsRefused() {
        when(executions.findByOrderIdAndExecId("S", "E1")).thenReturn(Optional.of(e1(ExecutionStatus.APPLIED)));
        when(executions.existsByOrderIdAndExecId("S", "E2")).thenReturn(true);

        assertRefused(context(ExecutionLifecycleAction.CORRECT, correction("E1-C", "0", "171")), "lastQty must be positive");
        assertRefused(context(ExecutionLifecycleAction.CORRECT, correction("E1-C", "250", "-1")), "lastPx must be positive");
        assertRefused(context(ExecutionLifecycleAction.CORRECT, correction(" ", "250", "171")), "execId");
        assertRefused(context(ExecutionLifecycleAction.CORRECT, correction("E2", "250", "171")), "already exists on order S");
        // 500 - 300 + 801 = 1001 > 1000
        assertRefused(context(ExecutionLifecycleAction.CORRECT, correction("E1-C", "801", "171")), "exceed orderQty");
    }
}
