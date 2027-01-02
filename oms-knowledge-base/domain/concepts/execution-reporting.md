---
aliases: [oms-concepts/execution-reporting]
type: Specification
title: "Execution Reporting: Fills, Busts, Whacks and Corrections"
description: "How a FIX execution report becomes an OMS command, how a fill is validated and applied, and how a trade is undone or changed afterwards: bust (trade break), whack (manual cancel) and trade correction."
tags: [executions, fills, execution-report, bust, trade-correction, fix]
status: stable
version: "2.0"
updated: "2027-01-02T08:11:41Z"
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/execution/ExecutionCommandProcessor.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/execution/ExecutionLifecycleCommandProcessor.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/execution/tasks/ValidateExecutionTask.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/execution/tasks/CalculateOrderQuantitiesTask.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/execution/tasks/ValidateExecutionLifecycleTask.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/execution/tasks/ApplyExecutionLifecycleTask.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OrderEventAppender.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/command/CommandRegistrations.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/CommandPipelineSequenceTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/execution/tasks/ValidateExecutionTaskTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ExecutionBustIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ExecutionCorrectionIntegrationTest.java"
relations:
  specifies: [/capabilities/execution-processing.md]
  decidedBy: [ADR-004]
---
# Execution Reporting: Fills, Busts, Whacks and Corrections

An execution report (FIX 35=8) is what a venue says about an order: accepted, traded, cancelled, rejected. This
page covers how the reports map to OMS commands, and the commands that change executions. The stored fields are
on [Execution](../model/execution.md).

## FIX execution report to OMS command

The OMS has no FIX session. A venue adapter, today the
[exchange simulator](../../architecture/context/exchange-simulator.md), turns each report into a command on the
`commands` topic. ExecType (150) says what happened and picks the command. OrdStatus (39) is the state that
results, and the OMS works that out itself.

| ExecType or message | Code | OMS command | Effect on the order |
|---|---|---|---|
| New | `0` | `OrderAcceptCmd` | UNACK → LIVE |
| Trade | `F` | `ExecutionCreateCmd` | Quantities; FILLED when nothing is open |
| Trade Cancel | `H` | `ExecutionBustCmd` | Fill taken off |
| Trade Correct | `G` | `ExecutionCorrectCmd` | Fill replaced by a corrected one |
| Canceled | `4` | `OrderCancelCmd` | LIVE → CXL |
| Replaced | `5` | `OrderReplaceCmd` | Pending quantity and price apply |
| Rejected | `8` | `OrderRejectCmd` | REJ |
| Expired | `C` | `OrderExpireCmd` | EXP |
| OrderCancelReject | 35=9 | `OrderCancelRejectCmd` | cancelState REJ |

The simulator sends no expiry, and a bust or correction only when a
[test tells it to](../../architecture/context/exchange-simulator.md#45-instructions-for-one-order). Otherwise those come from operations over the
[Command API](../interfaces/command-api.md) (role `oms-ops`), and expiry also from the OMS's own poll. The state
changes are on [Order Lifecycle](order-lifecycle.md).

## Pipeline that applies a fill

`ExecutionCommandProcessor` locks the order, root of its tree first, and runs these tasks in one transaction. The
list in its `pipeline()` method is the only place that sets the order; `CommandPipelineSequenceTest` pins it.

| # | Task | What it does |
|---|---|---|
| 1 | `DeduplicateCommandTask` | Refuses a `commandId` that the order already applied: a repeat, or a conflict when the content differs |
| 2 | `DeduplicateExecutionTask` | Refuses an `execId` that the order already has: a repeat, or a conflict when quantity or price differs |
| 3 | `CheckExpectedOrderVersionTask` | Compares the expected order version, if one is given |
| 4 | `ValidateExecutionTask` | Checks the fill, see below |
| 5 | `CalculateOrderQuantitiesTask` | `cumQty`, `leavesQty`, `notional`, `avgPx`; refuses an overfill |
| 6 | `DetermineOrderStateTask` | LIVE, or FILLED when `leavesQty` is 0 |
| 7 | `PersistExecutionTask` | Saves the execution |
| 8 | `UpdateOrderTask` | Saves the order |
| 9 | `PublishExecutionEventTask` | Appends the order event and stages the messages |
| 10 | `StageOrderExecutionTask` | Stages the message with the execution and its order |
| 11 | `RippleToParentTask` | Carries the fill up to the client order |

Messages leave through the outbox, never directly from the pipeline. Topics are on
[Kafka Topics](../interfaces/message-api.md), the calculation is on
[Order Quantities](../model/order-quantities.md).

## Validation of a fill

`ValidateExecutionTask` refuses a fill when:

- `orderId`, `execId`, `lastQty` or `lastPx` is missing, or quantity or price is not positive;
- it names no instrument, or its `symbol` or `securityId` differs from the order's;
- the order is a client order: fills belong to market orders;
- the order is not LIVE.

The venue's `cumQty` and `leavesQty` are ignored. The OMS computes its own, and refuses a fill that would lift
`cumQty` above `orderQty`.

**A repeated fill** is recognised before it is validated, so it is a duplicate whatever state the order has by
then. The unique key `(order_id, execid)` is the safety net. Over Kafka a repeat is acknowledged. Any other refused
fill, one that reuses an id with [other content](../../architecture/concepts/idempotence.md#same-id-other-content)
included, is kept on the dead-letter topic, because the trade did happen
([Kafka Messaging](../../architecture/patterns/kafka-messaging.md)).

## Bust, whack and correction compared

All three undo or change a fill that was already applied. They never delete the execution.

| | Bust (trade break) | Whack (manual cancel) | Correction |
|---|---|---|---|
| Who decides | The venue or the counterparty | The firm's own desk | The venue |
| Example | Erroneous trade, system error at the exchange | Compliance or client issue found afterwards | Wrong price or quantity reported |
| Command | `ExecutionBustCmd` | `ExecutionWhackCmd` | `ExecutionCorrectCmd` |
| Order event | `EXEC_BUST` | `EXEC_WHACK` | `EXEC_CORRECT` |
| Execution status after | `BUSTED` | `BUSTED` | `CORRECTED`, plus a new execution that is `APPLIED` |
| ExecType published | `H` | `H` | `G` |

The command names the order and the execution: `executionId` for a bust or whack, `execRefId` for a correction. A
correction also brings its own `execId`, `lastQty` and `lastPx`.

## Workflow of a bust or trade correction

`ExecutionLifecycleCommandProcessor` handles the three commands with one pipeline: `DeduplicateCommandTask`,
`CheckExpectedOrderVersionTask`, `ValidateExecutionLifecycleTask`, `ApplyExecutionLifecycleTask`,
`RecordExecutionLifecycleTask`, `StageOrderExecutionTask`, `RippleToParentTask`.

**Refused when** the execution is unknown or not `APPLIED`. A correction is also refused when its `execId` already
exists on the order, its values are not positive, or it would overfill the order or its client order. After a
correction, bust the correcting execution, not the original one. Over REST a refusal is a 400 problem detail; over
Kafka it is only logged in the [command log](../model/command-log.md), not dead-lettered.

**Effect on the order:**

- `cumQty` and `notional` lose the old fill and gain the correcting one, and `avgPx` follows.
- `leavesQty` = `orderQty` − `cumQty` while the order is LIVE or FILLED. In CXL, REJ, EXP and CLOSED it stays 0.
- FILLED goes back to LIVE when quantity reopens. LIVE becomes FILLED when a correction leaves nothing open.
- The client order follows in the same transaction: [Order Tree Handling](order-tree.md).

## Records of an undone or corrected trade

- **Order event.** One event, with `exec_id` naming the execution taken off or corrected.
- **Execution row.** It keeps what the venue reported and gets its new `status`, `order_version` and
  `reversed_at_order_version`.
- **`oms_executions`.** The execution taken off is published again with ExecType `H` or `G` and `execRefId` =
  itself. A correction publishes the correcting execution as a second record.
- **`oms_order_executions`.** One record: the execution taken off for a bust or whack, the correcting execution
  for a correction.
- **Order of messages.** The key is the root order id, so a consumer sees the change after the fill, on the same
  partition and with a higher `orderVersion`.

## Worked example of busting a fill

A market order buys 1,000 and gets two fills. Then the second one is busted.

| Step | `cumQty` | `leavesQty` | `avgPx` | State | Event |
|---|---|---|---|---|---|
| Fill 600 @ 50.00 | 600 | 400 | 50.00 | LIVE | `PARTIAL_FILL` |
| Fill 400 @ 50.50 | 1,000 | 0 | 50.20 | FILLED | `FILL` |
| Bust the fill of 400 | 600 | 400 | 50.00 | LIVE | `EXEC_BUST` |

If every fill is busted, `cumQty` is 0 and `avgPx` is null.

## Known gaps of execution processing

- Busts, whacks and corrections take effect at once. There is no approval step for the desk.
- No venue adapter sends them; the simulator has no trade breaks.
- FIX reason codes are not modelled.

## Related documents

[Execution Processing](../../capabilities/execution-processing.md),
[Message API](../interfaces/message-api.md#execution-messages),
[Task Orchestrator](../../framework/task-orchestrator.md),
[Glossary](../model/glossary.md)
