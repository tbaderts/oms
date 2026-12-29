---
aliases: [functional-requirements/FR-040-allocate-group-fills]
type: Requirement
title: "Allocate grouped fills back to client orders"
description: "Fills of a grouped order are allocated to its member client orders."
tags: [functional, order-grouping, allocation, pro-rata]
status: draft
updated: "2026-12-28T23:02:11Z"
id: "FR-040"
priority: "should"
implementation: "not-implemented"
capability: "/capabilities/order-grouping.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "/domain/concepts/planned-allocation-and-booking.md"
---
# Allocate grouped fills back to client orders

Each fill of a grouped market order is shared among its client orders in proportion to their quantities.

- The shares add up to the fill, and no member gets more than it still has open.
- Remaining units go to the members with the largest remainder, never simply to the last one.
- A bust or correction of the fill changes the shares in the same way.

Not built. The rules are in [Planned Allocation and Booking](../../domain/concepts/planned-allocation-and-booking.md).

Capability: [order-grouping](../order-grouping.md).
