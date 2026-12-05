package org.example.oms.service.command.validation;

import java.time.Instant;

import org.example.common.model.Order;
import org.example.oms.model.OrderTaskContext;

/**
 * What an order rule is evaluated against (SPEC-0102): the order, and the instant "now" is judged at,
 * the command's received time. Since SPEC-0103 also the pipeline's context: the pre-trade limit rules
 * read the command, share the values they compute through its metadata, and store a MARKET order's
 * reference price on its order.
 */
public record OrderRuleInput(Order order, Instant receivedAt, OrderTaskContext context) {

    /** An input with a fresh context of its own, holding just the order. */
    public OrderRuleInput(Order order, Instant receivedAt) {
        this(order, receivedAt, new OrderTaskContext(order));
    }
}
