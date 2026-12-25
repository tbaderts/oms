---
type: Capability
title: "Execution Processing"
description: "Applying venue fills to orders, and taking executions off again: busts, whacks and corrections (SPEC-0030)."
tags: [executions, fills, quantities]
status: draft
updated: "2026-12-25T10:30:00Z"
maturity: "implemented"
commands: ["ExecutionCreateCmd", "ExecutionBustCmd", "ExecutionWhackCmd", "ExecutionCorrectCmd"]
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/execution/ExecutionCommandProcessor.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/execution/tasks/ValidateExecutionTask.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/execution/tasks/CalculateOrderQuantitiesTask.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/execution/tasks/DetermineOrderStateTask.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/execution/tasks/UpdateOrderTask.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/execution/tasks/PersistExecutionTask.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/execution/ExecutionLifecycleCommandProcessor.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/execution/tasks/ApplyExecutionLifecycleTask.java"
---
# Execution Processing

## Summary

Fills reported by a venue update the order's quantities and state. A venue can break a trade (bust) or
correct it, and an operator can cancel an execution by hand (whack): the execution no longer counts,
and the order is recomputed from the executions still applied (SPEC-0030).

## Actors

The market (today the [exchange simulator](exchange-simulation.md)) for fills, busts and corrections; operators for whacks.

## Behaviour

`ExecutionCommandProcessor` runs, in the order `ExecutionCommandProcessor#pipeline()` declares
(the only place it is declared; `CommandPipelineSequenceTest` pins it): `DeduplicateCommandTask` →
`DeduplicateExecutionTask` → `CheckExpectedVersionTask` → `ValidateExecutionTask` → `CalculateOrderQuantitiesTask` →
`DetermineOrderStateTask` → `PersistExecutionTask` → `UpdateOrderTask` →
`PublishExecutionEventTask` → `ProjectTask` → `RippleToParentTask`. The first two and the last two
are shared with the other command pipelines: duplicate-command refusal, the optional
expected-version check, the order-state projection, and propagation of the fill to the parent
order of an order tree.

The order is loaded under its row **lock** first (SPEC-0048), as lifecycle commands do. Concurrent
fills on one order, from any instance or path, wait for each other and then apply on top, rather
than racing for the next event version and failing. The version check stays as the safety net. Once
order trees exist, the root order is locked first (SPEC-0022).

Since SPEC-0046:
- **Duplicate commandIds.** A fill whose commandId the order already applied is refused as a
  duplicate, even with a new execId: REST answers 409 `urn:oms:error:duplicate-command`, and Kafka
  acknowledges it. A repeated execId is refused by `DeduplicateExecutionTask` as
  `Execution already applied`, before the fill is validated (FR-017, SPEC-0135); it
  gets the same two answers, whatever its commandId (SPEC-0145).
- **Every fill stores its command.** The processor requires the `ExecutionCreateCmd`; the
  command-less overload is gone.
- **Command log.** Every fill command, applied or not, is recorded in the
  [command log](../domain/model/command-log.md).

Since SPEC-0069, a fill names its instrument, as a FIX ExecutionReport must (Symbol 55, or
SecurityID 48 with SecurityIDSource 22). `ValidateExecutionTask` refuses a fill:
- with neither `symbol` nor `securityId`: "Instrument is required: the fill carries neither symbol
  nor securityId";
- whose `symbol` differs from the order's, or whose `securityId` differs from the order's when both
  have one: the message names both values.
- with a `symbol` or `securityId` that is present but blank (Kafka commands have no length check).

A refused fill changes nothing: REST answers 400 (409 for a repeat), Kafka does not retry it, and the command log
records it as `REFUSED`. The venue traded all the same, so over Kafka a refused fill that is not a
repeat is written to `commands.oms-core.DLT` with the reason, for an operator to redrive or book
(SPEC-0135; [Kafka Messaging](../architecture/patterns/kafka-messaging.md#consuming-oms-core-commands), rule 4). A fill with only a `securityId` is accepted against an order with only a
`symbol`, since the OMS has no symbology mapping. The fill is stored and published on
`oms_executions` with the instrument as the venue reported it. The exchange simulator sends the
order's instrument on every fill.

## Busts, whacks and corrections (SPEC-0030)

`ExecutionLifecycleCommandProcessor` handles `ExecutionBustCmd`, `ExecutionWhackCmd` and
`ExecutionCorrectCmd` over REST and Kafka. Its pipeline locks the tree's root, then runs:
`DeduplicateCommandTask` → `CheckExpectedVersionTask` → `ValidateExecutionLifecycleTask` →
`ApplyExecutionLifecycleTask` → `RecordExecutionLifecycleTask` → `ProjectTask` → `RippleToParentTask`.

- **Naming the execution.** A command names the order (`orderId`) and the execution's `execId`
  (`executionId`; `execRefId` on a correction), since an `execId` is unique per order only.
- **Cost.** A fill, bust or correction reads the order's running `notional` and not the earlier
  executions, so the last fill of a large order costs what its second one did (SPEC-0143).
- **Bust and whack.** The execution becomes BUSTED and stops counting. The order's `cumQty` falls by its
  `lastQty` and its `notional` by `lastQty` × `lastPx`, `avgPx` follows from the two (nothing executed: no `avgPx`), and
  `leavesQty` = `orderQty` − `cumQty` while the order is LIVE or FILLED. A FILLED order with quantity
  reopened goes back to LIVE. A finished order (CXL, EXP, REJ, CLOSED) keeps its state and nothing open.
  The event is `EXEC_BUST` or `EXEC_WHACK`; the only difference is who sent it.
- **Correction.** The execution becomes CORRECTED and a correcting execution, with its own `execId`, the
  corrected `lastQty` and `lastPx`, ExecType G and `execRefId` = the original, is applied in its place.
  A LIVE order with nothing left open becomes FILLED, a FILLED one with quantity reopened LIVE. The event
  is `EXEC_CORRECT`, naming the original.
- **Published** (keyed by the root, after the fill they reverse):
  - a bust or whack: a record with ExecType H, `execId` and `execRefId` = the execution taken off, its
    `lastQty` and `lastPx`, and the order's quantities after, on `oms_executions` and
    `oms_order_executions`;
  - a correction: the execution corrected (ExecType G, `execRefId` = itself) on `oms_executions`, and
    the correcting execution (ExecType G, `execRefId` = the corrected one) on both topics;
  - the rule for consumers: a record whose `execRefId` equals its own `execId` is an execution taken
    off (H busted, G corrected); one naming another execution is the correcting one, which counts;
  - the order on `oms_orders`.
- **Refused, nothing written:** no `orderId`, an unknown order or execution, an execution no longer
  APPLIED (a second bust, a bust of a corrected execution: bust the correcting one instead), a
  correction with a non-positive `lastQty` or `lastPx`, an `execId` already on the order, or one that
  would take `cumQty` above `orderQty` or overfill the client order. REST answers a 400 problem detail
  (`urn:oms:error:execution-refused`, the reason in `detail`), Kafka acknowledges, and the command log
  records REFUSED. A REST body missing a required field (such as `orderId`) is rejected by validation
  before dispatch, as for every command (`urn:oms:error:validation-failed`, not logged). A repeated
  command id is a duplicate (409).
- **Order trees.** On a market order the change ripples to the client order in the same transaction:
  `cumQty`, `notional` and `avgPx` by the market order's change, the state both ways, and `placeQty` when the
  market order is finished and does not reopen the quantity. The client records `CHILD_EXEC_BUST` or
  `CHILD_EXEC_CORRECT` ([Order Capture](order-capture.md#client-orders-and-market-orders)).
- **No approval step.** Commands apply when they arrive; desk approval and auto-bust thresholds are not
  built.

## Use cases

- [UC-005 Report a fill](use-cases/UC-005-report-fill.md)
- [UC-006 Correct an execution](use-cases/UC-006-correct-execution.md)

## Requirements

- [FR-013 Apply fills to LIVE orders](functional-requirements/FR-013-apply-fills.md)
- [FR-014 Publish fills with the resulting position](functional-requirements/FR-014-publish-fills.md)
- [FR-015 Bust executions](functional-requirements/FR-015-bust-executions.md)
- [FR-016 Manually cancel (whack) executions](functional-requirements/FR-016-whack-executions.md)
- [FR-017 Reject duplicate executions](functional-requirements/FR-017-reject-duplicate-execution.md)
- [NFR-001 Idempotent command handling](non-functional-requirements/NFR-001-idempotent-command-handling.md)

## Interfaces and domain

[Command API](../domain/interfaces/command-api.md), [Kafka Topics](../domain/interfaces/message-api.md); [Execution](../domain/model/execution.md), [Order Quantities](../domain/model/order-quantities.md).

## Detailed specifications

- [Execution Reporting](../domain/concepts/execution-reporting.md)
- [Order Quantity Calculations](../domain/concepts/order-quantity-calculations.md)
- [Order Allocation Diagrams](../architecture/illustrations/order-allocation-diagrams.md)

## Known gaps

- The over-fill guard (a fill that would make `cumQty` exceed `orderQty` is refused) has no dedicated test.
- Fills stored before SPEC-0041 have no `avgPx` of their own.
- Execution Reporting describes desk approval of busts and whacks, which is not built.
- No SLA ingress time is taken for an `ExecutionCreateCmd` received over REST. Its command is
  recorded in the fill's event, as over Kafka (SPEC-0018).
- Differences from [Order Lifecycle](../domain/concepts/order-lifecycle.md), which reads as current behaviour:
  - §9.4 "Fill Without Acknowledgment" says to process a fill that arrives before the ack; the code
    refuses any fill unless the order is LIVE (FR-013).
  - §4.6 "UNACK → FILLED (Immediate Fill)" is not in the standard state machine.

## Verification

`ExchangeWorkflowIntegrationTest`, `EventSourcingIntegrationTest`, `OrderLifecycleIntegrationTest`, `OrderMapperExecutionTest`. Conventions: [Testing Patterns](../delivery/testing.md).
