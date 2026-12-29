---
type: Use Case
title: "Report a fill"
description: "The venue reports an execution; the OMS applies it to the order and publishes both."
tags: [use-case, fill, execution, trade]
status: stable
updated: "2026-12-28T23:02:13Z"
id: "UC-005"
actors: [/capabilities/actors/venue.md]
capability: "/capabilities/execution-processing.md"
---
# UC-005 Report a fill

The venue reports an execution; the OMS applies it to the order and publishes both.

Capability: [execution-processing](../execution-processing.md). Actors: [Venue](../actors/venue.md).

## Preconditions

- The order is LIVE.

## Main Flow

1. The venue sends `ExecutionCreateCmd` with an `execId`, the instrument, a quantity and a price.
2. The OMS checks the fill, stores the execution and updates `cumQty`, `leavesQty` and the average price.
3. The order becomes FILLED when nothing is open, else it stays LIVE.
4. The fill and the order are published on `oms_executions`, `oms_orders` and `oms_order_executions`.

## Alternative Flows

- The same `execId` arrives again: the fill is refused as a duplicate and nothing changes.
- The fill would exceed the order quantity, or the order is not LIVE: it is refused. Over Kafka it is kept for an operator (UC-024).
- The order was placed from a client order: the client order follows in the same transaction.

## Postconditions

- The order reflects the fill, and consumers get the fill with the order as it was after it.

## Requirements

- [FR-013 Apply fills to LIVE orders](../functional-requirements/FR-013-apply-fills.md)
- [FR-014 Publish fills with the resulting position](../functional-requirements/FR-014-publish-fills.md)
- [FR-017 Reject duplicate executions](../functional-requirements/FR-017-reject-duplicate-execution.md)
