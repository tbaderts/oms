---
aliases: [functional-requirements/FR-042-average-price]
type: Requirement
title: "Average-price allocations"
description: "Accounts in a block receive the same average price across its executions."
tags: [functional, block-allocation, average-price, fair-treatment]
status: draft
updated: "2026-12-28T23:10:45Z"
id: "FR-042"
priority: "should"
implementation: "not-implemented"
capability: "/capabilities/block-allocation.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "/domain/concepts/planned-allocation-and-booking.md"
---
# Average-price allocations

Every account of a block gets the same price: the average price of all its fills on the trade date. No
account gets a better or worse fill than another.

The rounding difference between the allocations and the executed amount is for post-trade to assign, not for
the OMS.

Not built. The rules are in [Planned Allocation and Booking](../../domain/concepts/planned-allocation-and-booking.md).

Capability: [block-allocation](../block-allocation.md).
