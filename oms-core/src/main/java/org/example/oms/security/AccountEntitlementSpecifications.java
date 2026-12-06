package org.example.oms.security;

import org.example.common.model.Execution;
import org.example.common.model.Order;
import org.example.oms.model.OrderExecutionProjectionRow;
import org.springframework.data.jpa.domain.Specification;

import jakarta.persistence.criteria.Subquery;

/**
 * The reader's {@link AccountEntitlement} as query predicates (SPEC-0105), so the database filters
 * and pages and counts hold only entitled rows. All accounts: no restriction. None: nothing matches.
 * Otherwise the row's account must be one of the reader's; a null account never matches {@code IN},
 * so orders without an account are visible to all-accounts readers only.
 */
public final class AccountEntitlementSpecifications {

    private AccountEntitlementSpecifications() {}

    public static Specification<Order> orders(AccountEntitlement entitlement) {
        return (root, query, cb) -> {
            if (entitlement.all()) {
                return cb.conjunction();
            }
            if (entitlement.none()) {
                return cb.disjunction();
            }
            return root.get("account").in(entitlement.accounts());
        };
    }

    /**
     * Executions have no account of their own: a fill belongs to its order's account (MKT legs carry
     * their client order's account), so {@code orderId IN (orders of the reader's accounts)}.
     */
    public static Specification<Execution> executions(AccountEntitlement entitlement) {
        return (root, query, cb) -> {
            if (entitlement.all()) {
                return cb.conjunction();
            }
            if (entitlement.none()) {
                return cb.disjunction();
            }
            Subquery<String> entitledOrders = query.subquery(String.class);
            var order = entitledOrders.from(Order.class);
            entitledOrders.select(order.get("orderId")).where(order.get("account").in(entitlement.accounts()));
            return root.get("orderId").in(entitledOrders);
        };
    }

    /** The order-execution projection carries the order's account on each row. */
    public static Specification<OrderExecutionProjectionRow> projection(AccountEntitlement entitlement) {
        return (root, query, cb) -> {
            if (entitlement.all()) {
                return cb.conjunction();
            }
            if (entitlement.none()) {
                return cb.disjunction();
            }
            return root.get("account").in(entitlement.accounts());
        };
    }
}
