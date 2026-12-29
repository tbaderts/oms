---
aliases: [functional-requirements/FR-041-allocate-block-executions]
type: Requirement
title: "Allocate block executions to accounts"
description: "Executions of a block order are allocated to the underlying accounts by a fair allocation method."
tags: [functional, block-allocation, allocation, accounts, pro-rata]
status: draft
updated: "2026-12-28T23:02:11Z"
id: "FR-041"
priority: "should"
implementation: "not-implemented"
capability: "/capabilities/block-allocation.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "/domain/concepts/planned-allocation-and-booking.md"
---
# Allocate block executions to accounts

The fills of a block order are allocated to the accounts it was traded for.

- The unit is one order on one trade date, allocated once the order is done for the day.
- Quantities are split pro rata; remaining units go to the accounts with the largest remainder, never
  simply to the last one.
- The allocated quantities add up to the executed quantity.

Not built. The rules are in [Planned Allocation and Booking](../../domain/concepts/planned-allocation-and-booking.md).

Capability: [block-allocation](../block-allocation.md).
