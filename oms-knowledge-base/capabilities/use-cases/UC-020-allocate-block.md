---
type: Use Case
title: "Allocate a block execution to accounts (planned)"
description: "A block order for several accounts is executed and allocated to them at one average price. Not built."
tags: [use-case, allocation, accounts, average-price, planned]
status: draft
updated: "2026-12-28T23:22:01Z"
id: "UC-020"
actors: [/capabilities/actors/operations-user.md]
capability: "/capabilities/block-allocation.md"
---
# UC-020 Allocate a block execution to accounts (planned)

A block order for several accounts is executed and allocated to them at one average price. Not built.

Capability: [block-allocation](../block-allocation.md). Actors: [Operations User](../actors/operations-user.md).

## Preconditions

- The block order is done for the day.

## Main Flow

1. The operations user allocates the executed quantity to the accounts of the client's instruction, pro rata.
2. Each account gets the average price of the day.

## Alternative Flows

- An allocation is wrong: it is reversed and done again.

## Postconditions

- The allocated quantities add up to the executed quantity.

## Requirements

- [FR-041 Allocate block executions to accounts](../functional-requirements/FR-041-allocate-block-executions.md)
- [FR-042 Average-price allocations](../functional-requirements/FR-042-average-price.md)
