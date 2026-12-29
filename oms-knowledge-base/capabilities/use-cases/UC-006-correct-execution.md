---
type: Use Case
title: "Correct an execution"
description: "A wrong trade is busted, whacked or corrected, and the order is recomputed as if it had traded only what still counts."
tags: [use-case, bust, whack, trade-correction, undo-a-trade]
status: stable
updated: "2026-12-28T23:09:41Z"
id: "UC-006"
actors: [/capabilities/actors/operations-user.md, /capabilities/actors/venue.md]
capability: "/capabilities/execution-processing.md"
---
# UC-006 Correct an execution

A wrong trade is busted, whacked or corrected, and the order is recomputed as if it had traded only what still counts.

Capability: [execution-processing](../execution-processing.md). Actors: [Operations User](../actors/operations-user.md), [Venue](../actors/venue.md).

## Preconditions

- The execution exists on the order and still counts (APPLIED).

## Main Flow

1. An operations user sends `ExecutionBustCmd`, `ExecutionWhackCmd` or `ExecutionCorrectCmd` over REST, or a venue sends a bust or correction over Kafka. The command names the order and the execution: as `executionId` in a bust or whack, as `execRefId` in a correction, whose `execId` is that of the new execution.
2. The execution is marked BUSTED, or CORRECTED with a correcting execution in its place.
3. The order's quantities, average price and state are recomputed. A FILLED order with quantity open again goes back to LIVE.
4. The change is recorded and published.
5. For a market order, its client order follows in the same transaction.

## Alternative Flows

- The caller has no role `oms-ops`: REST answers `403`.
- The order or execution is unknown, the execution no longer counts, or a correction would overfill the order: the command is refused and nothing changes.
- The same command arrives again: it is refused as a duplicate.

## Postconditions

- The order's quantities include only the executions that still count.

## Requirements

- [FR-015 Bust executions](../functional-requirements/FR-015-bust-executions.md)
- [FR-016 Manually cancel (whack) executions](../functional-requirements/FR-016-whack-executions.md)
- [FR-074 Correct executions](../functional-requirements/FR-074-correct-executions.md)
