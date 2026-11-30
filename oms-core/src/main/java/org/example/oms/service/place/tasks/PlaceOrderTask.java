package org.example.oms.service.place.tasks;

import org.example.common.model.Order;
import org.example.common.model.cmd.OrderPlaceCmd;
import org.example.common.orchestration.Task;
import org.example.common.orchestration.TaskResult;
import org.example.oms.model.OrderTaskContext;
import org.example.oms.service.tree.TreeLock;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

/**
 * Locks the client order a placement addresses, root first (SPEC-0022), so placements and every other
 * change to its tree run one after the other: two placements cannot both pass the over-placement check
 * against the same unplaced quantity.
 */
@Component
@RequiredArgsConstructor
public class PlaceOrderTask implements Task<OrderTaskContext> {

    /** Context key carrying the client order placed from. */
    public static final String CLIENT = "clientOrder";

    /** Context key set when the client order does not exist (404 on REST). */
    public static final String NOT_FOUND = "notFound";

    private final TreeLock treeLock;

    @Override
    public TaskResult execute(OrderTaskContext context) {
        OrderPlaceCmd command = (OrderPlaceCmd) context.getCommand();
        String orderId = command.getOrderId();
        if (orderId == null || orderId.isBlank()) {
            context.markValidationFailed("orderId is required");
            return TaskResult.failed(getName(), "orderId is required");
        }

        TreeLock.Locked locked = treeLock.lock(orderId).orElse(null);
        if (locked == null) {
            String message = "Order not found: " + orderId;
            context.put(NOT_FOUND, true);
            context.markValidationFailed(message);
            return TaskResult.failed(getName(), message);
        }

        Order client = locked.member();
        context.setOrder(client);
        context.put(CLIENT, client);
        return TaskResult.success(getName(), "Locked client order " + orderId);
    }

    @Override
    public int getOrder() {
        return 50;
    }
}
