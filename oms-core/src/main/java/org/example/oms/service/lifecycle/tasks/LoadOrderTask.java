package org.example.oms.service.lifecycle.tasks;

import org.example.common.model.Order;
import org.example.common.orchestration.Task;
import org.example.common.orchestration.TaskResult;
import org.example.oms.model.OrderTaskContext;
import org.example.oms.service.tree.TreeLock;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Loads the order a lifecycle command refers to. The command's orderId is read from the context key
 * {@link #ORDER_ID}, which the processor sets.
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class LoadOrderTask implements Task<OrderTaskContext> {

    /** Context key carrying the orderId named by the command. */
    public static final String ORDER_ID = "orderId";

    private final TreeLock treeLock;

    @Override
    public TaskResult execute(OrderTaskContext context) {
        String orderId = context.<String>get(ORDER_ID).orElse(null);

        if (orderId == null || orderId.isBlank()) {
            return fail(context, "orderId is required");
        }

        // Locked, root first (SPEC-0022), so that concurrent commands on this order, and on any order
        // of its tree, run one after the other. TreeLock also remembers both as loaded, for the
        // event's record of what this command changes (SPEC-0049).
        TreeLock.Locked locked = treeLock.lock(orderId).orElse(null);
        if (locked == null) {
            return fail(context, "Order not found: " + orderId);
        }

        Order order = locked.member();
        context.setOrder(order);
        // A detached copy: saving the change merges into the loaded instance, which would no longer show
        // the order as it was.
        context.put(TreeLock.ORIGINAL, order.toBuilder().build());
        if (locked.root() != null) {
            context.put(TreeLock.ROOT, locked.root());
        }
        return TaskResult.success(getName(), "Loaded order " + orderId);
    }

    private TaskResult fail(OrderTaskContext context, String message) {
        context.markValidationFailed(message);
        return TaskResult.failed(getName(), message);
    }

    @Override
    public int getOrder() {
        return 50;
    }
}
