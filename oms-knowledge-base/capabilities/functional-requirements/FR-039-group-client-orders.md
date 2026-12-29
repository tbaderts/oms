---
aliases: [functional-requirements/FR-039-group-client-orders]
type: Requirement
title: "Group client orders for the market"
description: "The execution desk can combine client orders for the same security and price into one grouped market order."
tags: [functional, order-grouping, bulk-order, execution-desk, rebalance]
status: draft
updated: "2026-12-28T23:10:45Z"
id: "FR-039"
priority: "should"
implementation: "not-implemented"
capability: "/capabilities/order-grouping.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "/domain/concepts/planned-allocation-and-booking.md"
---
# Group client orders for the market

The desk can put several client orders into one market order.

- The members have the same instrument, side, order type and price.
- The market order's quantity is the sum of the members' quantities.
- While a client order is in a group it takes no cancel or replace of its own, only through the group.

Not built. What blocks it is in [Planned Allocation and Booking](../../domain/concepts/planned-allocation-and-booking.md).

Capability: [order-grouping](../order-grouping.md).
