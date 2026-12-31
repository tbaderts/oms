package org.omslab.core.service;

/**
 * The event that caused another order's event (SPEC-0022): a market order's event that rippled to its
 * client order. Stored on the client's event as {@code caused_by_order_id} and {@code caused_by_order_version}.
 *
 * @param orderId the market order whose event caused it
 * @param orderVersion the market order's version after that event
 */
public record Cause(String orderId, long orderVersion) {}
