package org.omslab.core.service.command.tasks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.omslab.common.model.Order;
import org.omslab.common.model.cmd.OrderCancelRequestCmd;
import org.omslab.common.model.cmd.OrderCreateCmd;
import org.omslab.common.orchestration.TaskResult;
import org.omslab.core.model.OrderTaskContext;
import org.junit.jupiter.api.Test;

/** SPEC-0050: the expected-version check on its own: no version, equal, unequal, and a create. */
class CheckExpectedOrderVersionTaskTest {

    private final CheckExpectedOrderVersionTask task = new CheckExpectedOrderVersionTask();

    @Test
    void withoutAnExpectedVersionThereIsNoCheck() {
        assertTrue(run(new OrderCancelRequestCmd().orderId("O1"), order("O1", 5)).isSuccess());
    }

    @Test
    void theCurrentVersionPasses() {
        assertTrue(run(new OrderCancelRequestCmd().orderId("O1").expectedOrderVersion(5L), order("O1", 5)).isSuccess());
    }

    @Test
    void anotherVersionIsRefusedNamingBoth() {
        TaskResult result = run(new OrderCancelRequestCmd().orderId("O1").expectedOrderVersion(4L), order("O1", 5));

        assertFalse(result.isSuccess());
        assertEquals("Expected version 4 but order O1 is at version 5", result.getMessage());
    }

    @Test
    void aCreateExpectsVersionZero() {
        assertTrue(run(new OrderCreateCmd().expectedOrderVersion(0L), order(null, 0)).isSuccess());

        TaskResult refused = run(new OrderCreateCmd().expectedOrderVersion(3L), order(null, 0));
        assertFalse(refused.isSuccess());
        assertEquals("Expected version 3 but the order is new (version 0)", refused.getMessage());
    }

    private TaskResult run(org.omslab.common.model.cmd.Command command, Order order) {
        OrderTaskContext context = new OrderTaskContext(order);
        context.setCommand(command);
        return task.execute(context);
    }

    private static Order order(String orderId, long version) {
        return Order.builder().orderId(orderId).version(version).build();
    }
}
