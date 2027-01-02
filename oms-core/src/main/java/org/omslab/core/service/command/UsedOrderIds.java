package org.omslab.core.service.command;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

/**
 * The order ids that belong to an order, current or archived (SPEC-0204): the only code that reads or
 * writes {@code archived_order_ids}.
 *
 * <p>Archiving deletes an order here, but the archive replica keeps it, so its id must not be used
 * again. The ids are kept for good, one row per archived order.
 */
@Component
@RequiredArgsConstructor
public class UsedOrderIds {

    private final JdbcTemplate jdbc;

    /**
     * Whether an order has or had this id. One statement, so one snapshot: archiving moves the id from
     * one table to the other in one transaction, and two statements could miss it in both.
     */
    public boolean isUsed(String orderId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "select exists (select 1 from orders where order_id = ?)"
                        + " or exists (select 1 from archived_order_ids where order_id = ?)",
                Boolean.class, orderId, orderId));
    }

    /** Keeps the id of an order that is being archived. Call in the transaction that deletes the order. */
    public void recordArchived(String orderId) {
        jdbc.update("insert into archived_order_ids (order_id) values (?) on conflict do nothing", orderId);
    }
}
