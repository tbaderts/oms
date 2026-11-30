---
type: Use Case
title: "Correct an execution"
description: "An execution is busted, manually cancelled (whacked) or corrected, and the order is recomputed as if it had traded only what still counts (SPEC-0030)."
tags: [use-case, executions]
status: draft
updated: "2026-11-30T12:00:00Z"
id: "UC-006"
actors: [/capabilities/actors/operations-user.md, /capabilities/actors/venue.md]
capability: "/capabilities/execution-processing.md"
---
# UC-006 Correct an execution

An execution is busted, manually cancelled (whacked) or corrected, and the order is recomputed as if
it had traded only what still counts (SPEC-0030).

Capability: [execution-processing](../execution-processing.md). Actors: [Operations User](../actors/operations-user.md), [Venue](../actors/venue.md).

## Preconditions

- The execution exists on the order and is APPLIED.

## Main Flow

1. The venue sends `ExecutionBustCmd` or `ExecutionCorrectCmd`, or an operations user sends
   `ExecutionWhackCmd`, naming the order and the execution's `execId`.
2. The OMS takes the execution off: BUSTED for a bust or whack, CORRECTED for a correction, which also
   applies the correcting execution (its own `execId`, the corrected quantity and price, `execRefId` =
   the original).
3. The order's `cumQty`, `leavesQty`, `avgPx` and state are recomputed: a FILLED order with quantity
   reopened goes back to LIVE, a LIVE one with nothing left open becomes FILLED.
4. The change is recorded as `EXEC_BUST`, `EXEC_WHACK` or `EXEC_CORRECT` and published: ExecType H for
   a bust or whack, G for a correction, with `execRefId`, on `oms_executions` and
   `oms_order_executions`.
5. On a market order, the client order follows in the same transaction (`CHILD_EXEC_BUST`,
   `CHILD_EXEC_CORRECT`).

## Alternative Flows

- The order or execution is unknown, the execution is no longer APPLIED, or a correction is unsound
  (non-positive values, an existing `execId`, an overfill): the command is refused and nothing changes.
- The same command id arrives again: refused as a duplicate.

## Postconditions

- The order's quantities include only the executions still applied.

## Requirements

- [FR-015](../functional-requirements/FR-015-bust-executions.md)
- [FR-016](../functional-requirements/FR-016-whack-executions.md)
