package org.omslab.core.service.lifecycle.tasks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.omslab.common.model.Execution;
import org.omslab.common.model.Order;
import org.omslab.common.model.cmd.ExecutionCreateCmd;
import org.omslab.core.model.OrderTaskContext;
import org.omslab.core.repository.ExecutionRepository;
import org.omslab.core.repository.OrderEventRepository;
import org.omslab.core.service.RepeatConflict;
import org.omslab.core.service.command.CommandContent;

/** SPEC-0205: a fill under a commandId that the order used for another command. */
class DeduplicateCommandTaskTest {

    private final OrderEventRepository events = mock(OrderEventRepository.class);
    private final CommandContent content = mock(CommandContent.class);
    private final ExecutionRepository executions = mock(ExecutionRepository.class);
    private final DeduplicateCommandTask task = new DeduplicateCommandTask(events, content, executions);

    @BeforeEach
    void theCommandIdIsUsedForAnotherFill() {
        when(events.findCommandJson("ORD-1", "C-1")).thenReturn(Optional.of("{}"));
        when(content.difference(any(), any())).thenReturn(Optional.of("execId E-1 -> E-2"));
    }

    @Test
    void aFillThatIsNotStoredIsAConflict() throws Exception {
        when(executions.findByOrderIdAndExecId("ORD-1", "E-2")).thenReturn(Optional.empty());
        OrderTaskContext context = fill("30", "171");

        assertTrue(task.execute(context).isFailed());

        assertConflict(context);
    }

    @Test
    void aFillStoredWithAnotherQuantityIsAConflict() throws Exception {
        stored("40", "171");
        OrderTaskContext context = fill("30", "171");

        assertTrue(task.execute(context).isFailed());

        assertConflict(context);
    }

    /** The fill is booked, so nothing is missing and its order tree must not be held. */
    @Test
    void aFillThatIsStoredIsARepeat() throws Exception {
        stored("30.00000000", "171.00000000");
        OrderTaskContext context = fill("30", "171");

        assertTrue(task.execute(context).isFailed());

        assertTrue(context.isAlreadyApplied());
        assertNull(context.getConflict());
    }

    /** An unreadable stored command shows no difference, but the fill must not be lost. */
    @Test
    void aFillThatIsNotStoredIsAConflictEvenWithoutADifference() throws Exception {
        when(content.difference(any(), any())).thenReturn(Optional.empty());
        when(executions.findByOrderIdAndExecId("ORD-1", "E-2")).thenReturn(Optional.empty());
        OrderTaskContext context = fill("30", "171");

        assertTrue(task.execute(context).isFailed());

        assertConflict(context);
    }

    @Test
    void aStoredFillWithoutADifferenceIsADuplicate() throws Exception {
        when(content.difference(any(), any())).thenReturn(Optional.empty());
        stored("30", "171");
        OrderTaskContext context = fill("30", "171");

        assertTrue(task.execute(context).isFailed());

        assertTrue(context.isDuplicateCommand());
        assertNull(context.getConflict());
    }

    private static void assertConflict(OrderTaskContext context) {
        assertEquals(RepeatConflict.COMMAND_ID, context.getConflict().idName());
        assertEquals("C-1", context.getConflict().id());
        assertFalse(context.isAlreadyApplied());
        assertFalse(context.isDuplicateCommand());
    }

    private void stored(String lastQty, String lastPx) {
        when(executions.findByOrderIdAndExecId("ORD-1", "E-2")).thenReturn(Optional.of(execution(lastQty, lastPx)));
    }

    private static OrderTaskContext fill(String lastQty, String lastPx) {
        OrderTaskContext context = new OrderTaskContext(Order.builder().orderId("ORD-1").build());
        ExecutionCreateCmd command = new ExecutionCreateCmd();
        command.setCommandId("C-1");
        context.setCommand(command);
        context.setExecution(execution(lastQty, lastPx));
        return context;
    }

    private static Execution execution(String lastQty, String lastPx) {
        return Execution.builder().orderId("ORD-1").execId("E-2")
                .lastQty(new BigDecimal(lastQty)).lastPx(new BigDecimal(lastPx)).build();
    }
}
