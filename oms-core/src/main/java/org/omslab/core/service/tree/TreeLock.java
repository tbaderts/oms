package org.omslab.core.service.tree;

import java.util.Optional;

import org.omslab.common.model.Order;
import org.omslab.core.repository.OrderRepository;
import org.omslab.core.service.command.LoadedOrders;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

/**
 * Locks an order for a command that changes it, root first (SPEC-0022).
 *
 * <p>A change to a market order also changes its client order, in the same transaction. Every
 * command that changes a member of a tree therefore takes the root's row lock before the member's:
 * writes to one tree run one after the other, different trees run in parallel, and since every
 * transaction locks in the same order, none can wait on another in reverse. A standalone order is its
 * own root, so it is locked once, as before. The order's version ({@code version}) stays as the safety
 * net against a stale read.
 *
 * <p>Both orders are remembered as loaded, for the record of what the command changes (SPEC-0049).
 */
@Component
@RequiredArgsConstructor
public class TreeLock {

    /** Context key carrying the tree's root as locked, for the ripple to the parent. */
    public static final String ROOT = "treeRoot";

    /** Context key carrying the member as loaded, before the command changed it. */
    public static final String ORIGINAL = "originalOrder";

    private final OrderRepository orders;

    /**
     * The order and its tree's root, both locked until the transaction ends.
     *
     * @param member the order a command changes and the root of its tree; {@code root} is
     *     {@code member} for a root, and null when the root is no longer stored (archived)
     */
    public record Locked(Order member, Order root) {}

    /** Locks the order's root, then the order; empty when there is no such order. */
    public Optional<Locked> lock(String orderId) {
        // The root never changes once an order exists, so reading it without a lock is safe.
        Optional<String> rootId = orders.findRootOrderIdByOrderId(orderId);
        if (rootId.isEmpty()) {
            return Optional.empty();
        }
        Order root = orders.findLockedByOrderId(rootId.get()).orElse(null);
        if (root != null) {
            LoadedOrders.remember(root);
        }
        if (orderId.equals(rootId.get())) {
            return Optional.ofNullable(root).map(r -> new Locked(r, r));
        }
        return orders.findLockedByOrderId(orderId).map(member -> {
            LoadedOrders.remember(member);
            return new Locked(member, root);
        });
    }
}
