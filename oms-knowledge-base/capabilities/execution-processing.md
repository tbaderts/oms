---
type: Capability
title: "Execution Processing"
description: "Applying the fills a venue reports, and undoing or correcting a wrong trade: bust, whack and correction."
tags: [executions, fills, trade, bust, undo-a-wrong-trade, trade-correction, average-price]
status: stable
updated: "2026-12-28T23:02:14Z"
maturity: "implemented"
commands: ["ExecutionCreateCmd", "ExecutionBustCmd", "ExecutionWhackCmd", "ExecutionCorrectCmd"]
features: ["openapi:/execute"]
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/execution/ExecutionCommandProcessor.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/execution/ExecutionLifecycleCommandProcessor.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/execution/ExecutionCorrection.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/execution/tasks/ValidateExecutionTask.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ExchangeWorkflowIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ExecutionBustIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ExecutionCorrectionIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/VenueFactRefusalIntegrationTest.java"
---
# Execution Processing

A fill changes the quantities, average price and state of its order. A trade that turns out wrong can be
taken off again or corrected, and the order is recomputed from what still counts.

## How a fill is applied

`ExecutionCreateCmd` names the order, an `execId`, the instrument, a quantity and a price. The OMS:

- adds the quantity to `cumQty`, recomputes `leavesQty` and `avgPx`, and sets FILLED when nothing is open;
- stores the execution, records `PARTIAL_FILL` or `FILL`, and publishes the fill and the order;
- updates the client order in the same transaction, if the order was placed from one.

**A fill is refused** when the order is not LIVE, when it would exceed `orderQty`, or when its instrument is
missing or differs from the order's. The trade happened at the venue all the same, so over Kafka the refused
fill is kept for an operator ([Failure Inspection and Recovery](failure-recovery.md)). A repeated `execId` is a
duplicate and is only acknowledged.

## How a wrong trade is undone or corrected

| Command | Meaning | The execution becomes | Event |
|---|---|---|---|
| `ExecutionBustCmd` | the trade is broken | BUSTED | `EXEC_BUST` |
| `ExecutionWhackCmd` | an operator takes it off by hand | BUSTED | `EXEC_WHACK` |
| `ExecutionCorrectCmd` | quantity or price was wrong | CORRECTED, and a correcting execution counts instead | `EXEC_CORRECT` |

- A FILLED order with quantity open again goes back to LIVE. A finished order (CXL, EXP, REJ, CLOSED) keeps
  its state.
- **Refused:** an unknown execution, one that no longer counts, and a correction that would overfill the
  order.
- Over REST these commands need the role `oms-ops`. They apply as soon as they arrive.

## Actors and use cases of execution processing

- [UC-005 Report a fill](use-cases/UC-005-report-fill.md): [Venue](actors/venue.md)
- [UC-006 Correct an execution](use-cases/UC-006-correct-execution.md): [Venue](actors/venue.md), [Operations User](actors/operations-user.md)

## Requirements of execution processing

- [FR-013 Apply fills to LIVE orders](functional-requirements/FR-013-apply-fills.md)
- [FR-014 Publish fills with the resulting position](functional-requirements/FR-014-publish-fills.md)
- [FR-017 Reject duplicate executions](functional-requirements/FR-017-reject-duplicate-execution.md)
- [FR-015 Bust executions](functional-requirements/FR-015-bust-executions.md)
- [FR-016 Manually cancel (whack) executions](functional-requirements/FR-016-whack-executions.md)
- [FR-074 Correct executions](functional-requirements/FR-074-correct-executions.md)
- [NFR-001 Idempotent command handling](non-functional-requirements/NFR-001-idempotent-command-handling.md)
- [NFR-024 Amounts are exact](non-functional-requirements/NFR-024-amounts-are-exact.md)

## Interfaces and details of execution processing

- [Command API](../domain/interfaces/command-api.md)
- [Message API](../domain/interfaces/message-api.md)
- [Execution](../domain/model/execution.md)
- [Order Quantities](../domain/model/order-quantities.md): how the numbers are computed
- [Execution Reporting](../domain/concepts/execution-reporting.md): fills, busts and corrections in detail
- [Idempotence](../architecture/concepts/idempotence.md): how a repeated fill is recognised
- [Order Tree Handling](../domain/concepts/order-tree.md): the rules between client and market orders

## Known gaps of execution processing

- No second person approves a bust, whack or correction.
- A fill that arrives after the OMS expired the order cannot be applied (TD-28).
- The UI has no screen for busts and corrections.
