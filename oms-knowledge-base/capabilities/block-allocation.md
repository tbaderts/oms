---
type: Capability
title: "Block Allocation and Average Pricing"
description: "Trading one block for many accounts and allocating it to them at one average price. Planned, not built."
tags: [block-orders, allocation, average-pricing, pro-rata, accounts, planned]
status: draft
updated: "2026-12-28T23:02:15Z"
maturity: "planned"
commands: []
features: []
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "/domain/concepts/planned-allocation-and-booking.md"
---
# Block Allocation and Average Pricing

Not built. An asset manager trades one large order for many accounts and then says who gets what.

## What block allocation will do

The executed quantity of a block is divided among the accounts, and every account gets the same average price.
The rules for dividing and rounding are in
[Planned Allocation and Booking](../domain/concepts/planned-allocation-and-booking.md).

## Actors and use cases of block allocation and average pricing

- [UC-020 Allocate a block execution to accounts (planned)](use-cases/UC-020-allocate-block.md): [Operations User](actors/operations-user.md)

## Requirements of block allocation and average pricing

- [FR-041 Allocate block executions to accounts](functional-requirements/FR-041-allocate-block-executions.md)
- [FR-042 Average-price allocations](functional-requirements/FR-042-average-price.md)

## Interfaces and details of block allocation and average pricing

- [Planned Allocation and Booking](../domain/concepts/planned-allocation-and-booking.md): allocation and rounding

## Known gaps of block allocation and average pricing

- Nothing is built.
