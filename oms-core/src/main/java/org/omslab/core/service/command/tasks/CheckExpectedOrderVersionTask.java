package org.omslab.core.service.command.tasks;

import org.omslab.common.model.Order;
import org.omslab.common.model.cmd.Command;
import org.omslab.common.orchestration.Task;
import org.omslab.common.orchestration.TaskResult;
import org.omslab.core.model.OrderTaskContext;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * Refuses a command that names an order version other than the order's current one (SPEC-0050).
 *
 * <p>A sender sets {@code expectedOrderVersion} to the order's version as it saw it (its
 * {@code version} on search; 0 for a create, whose order is new). If the order has moved on,
 * the command was decided on a stale view: it is refused, not treated as a conflict, since sending
 * it again cannot succeed. Without {@code expectedOrderVersion} there is no check.
 *
 * <p>Runs in the create, lifecycle and fill pipelines, after the order was loaded under its row
 * lock (so it compares against the version the command would change) and after
 * {@code DeduplicateCommandTask} (75), so a resent command is still reported as a duplicate.
 */
@Component
@Slf4j
public class CheckExpectedOrderVersionTask implements Task<OrderTaskContext> {

    @Override
    public TaskResult execute(OrderTaskContext context) {
        Command command = context.getCommand();
        Long expected = command != null ? command.getExpectedOrderVersion() : null;
        if (expected == null) {
            return TaskResult.success(getName(), "No expected version");
        }
        Order order = context.getOrder();
        long actual = order != null ? order.getVersion() : 0;
        if (expected == actual) {
            return TaskResult.success(getName(), "Order is at the expected version " + actual);
        }
        String message = command instanceof org.omslab.common.model.cmd.OrderCreateCmd
                ? String.format("Expected version %d but the order is new (version 0)", expected)
                : String.format("Expected version %d but order %s is at version %d", expected,
                        order != null ? order.getOrderId() : "(unknown)", actual);
        log.debug("Command refused on version: {}", message);
        return TaskResult.failed(getName(), message);
    }
}
