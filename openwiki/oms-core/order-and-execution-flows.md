---
type: domain-flow
title: Order Lifecycle and Execution Processing
description: The business flows inside oms-core. Covers order creation, the table-driven lifecycle commands (accept, reject, cancel, cancel request and reject, expire, close), fill processing with quantity and average-price maths and state determination, execution busts, and the scheduled expiry and end-of-day close.
tags: [oms-core, order-lifecycle, state-machine, executions, fills, end-of-day, fix]
verified:
  - by: openwiki/0.5.1
    at: 2026-11-28T15:24:01.330Z
sources:
  - id: openwiki-source-fa413dc8ff01c4286e05a039
    resource: repo://oms-core/src/main/java/org/example/common/state/OrderStateMachineConfig.java
  - id: openwiki-source-1bcb9e7d847c4fe66c524d74
    resource: repo://oms-core/src/main/java/org/example/oms/service/command/OrderCreateCommandProcessor.java
  - id: openwiki-source-5df7482cf26e6fc782192563
    resource: repo://oms-core/src/main/java/org/example/oms/service/command/tasks/SetOrderStateTask.java
  - id: openwiki-source-c10a600242b858cdba44f029
    resource: repo://oms-core/src/main/java/org/example/oms/service/command/tasks/ValidateOrderTask.java
  - id: openwiki-source-1bc2ecec688f73d15b61f6b3
    resource: repo://oms-core/src/main/java/org/example/oms/service/endofday/EndOfDayScheduler.java
  - id: openwiki-source-a3156a69c80144443c1c4db7
    resource: repo://oms-core/src/main/java/org/example/oms/service/endofday/EndOfDayService.java
  - id: openwiki-source-920f8b4ec33b29746528342b
    resource: repo://oms-core/src/main/java/org/example/oms/service/endofday/OrderExpiryService.java
  - id: openwiki-source-908912703312ebb7126706e8
    resource: repo://oms-core/src/main/java/org/example/oms/service/execution/ExecutionCommandProcessor.java
  - id: openwiki-source-30396d77ea6bb445f785a849
    resource: repo://oms-core/src/main/java/org/example/oms/service/execution/tasks/CalculateOrderQuantitiesTask.java
  - id: openwiki-source-6cf8ea8259d287052b91ffa3
    resource: repo://oms-core/src/main/java/org/example/oms/service/execution/tasks/DetermineOrderStateTask.java
  - id: openwiki-source-832659457eaf0587c68b8089
    resource: repo://oms-core/src/main/java/org/example/oms/service/execution/tasks/ValidateExecutionTask.java
  - id: openwiki-source-27b893143713c25410bf167a
    resource: repo://oms-core/src/main/java/org/example/oms/service/lifecycle/LifecycleAction.java
  - id: openwiki-source-4d0d5e21ebbfcb329b4b9301
    resource: repo://oms-core/src/main/java/org/example/oms/service/lifecycle/OrderLifecycleCommandProcessor.java
  - id: openwiki-source-522c94a1786b9e8624e888b7
    resource: repo://oms-core/src/main/java/org/example/oms/service/lifecycle/tasks/ApplyLifecycleActionTask.java
  - id: openwiki-source-2d169af38e7f8ef1b6bcdfbb
    resource: repo://oms-core/src/main/java/org/example/oms/service/lifecycle/tasks/LoadOrderTask.java
  - id: openwiki-source-b09af75ded008fb5dc8dc754
    resource: repo://oms-core/src/main/java/org/example/oms/service/lifecycle/tasks/ValidateLifecycleActionTask.java
  - id: openwiki-source-95d1e1a66358a584981cf13e
    resource: repo://oms-core/src/main/java/org/example/oms/service/OrderEventAppender.java
  - id: openwiki-source-d39741f92723b09cca47f09a
    resource: repo://oms-core/src/main/resources/application.yml
  - id: openwiki-source-55026632352a26f235691d8a
    resource: repo://oms-core/src/test/java/org/example/oms/integration/ExecutionLifecycleIntegrationTest.java
generated: { by: "claude-code", at: "2026-11-28T15:24:01.330Z" }
---

# Order Lifecycle and Execution Processing

Every flow on this page runs as a [task pipeline](task-pipelines-and-state-machines.md) inside the
transaction opened by `CommandDispatcher`. See [Command Intake and Dispatch](command-processing.md).
Each one ends by calling `OrderEventAppender`, which writes the event and the outbox rows. See
[Event Log, Versioning and Replay](event-log-and-versioning.md).

## Order states

The OMS runs one order state machine, `OrderStateMachineConfig.product()` (SPEC-0029):

```text
NEW    -> UNACK
UNACK  -> LIVE | REJ | EXP
LIVE   -> FILLED | CXL | REJ | EXP | CLOSED
FILLED -> LIVE            (only for a bust that reopens quantity, SPEC-0044)
FILLED | CXL | REJ | EXP -> CLOSED
CLOSED                    (the only terminal state)
```

Each order also has a **cancel state** (`CancelState`, checked by `CancelStateMachineConfig`). It
tracks a client cancel request on its own: `PCXL` means pending, `REJ` means the venue refused the
request, and `CXL` means the order was cancelled. Executions have an `ExecutionStatus` machine of their
own, used for busts and corrections.

Processors get the order machine from `OrderStateMachines.forOrder(order)`. The intent is to choose a
configuration per order leg once order trees exist (SPEC-0022). Today every order is its own root.

## Create: `OrderCreateCommandProcessor`

Pipeline `OrderCreationPipeline` (sorted by task order, stop on first failure):

| Order | Task | What it does |
|---|---|---|
| 80 | `CheckExpectedVersionTask` | `expectedVersion`, if set, must be 0 |
| 100 | `ValidateOrderTask` | Required: symbol, side, orderQty, ordType, account, **sessionId**, clOrdId. Quantity > 0. LIMIT needs a price, STOP needs a stopPx |
| 200 | `AssignOrderIdTask` | Generates the `orderId` |
| 300 | `SetOrderStateTask` | Validates NEW→UNACK and sets **UNACK**, `transactTime`, `sendingTime`. Stamps the SLA checkpoints (ingress, ack, release) |
| 400 | `PersistOrderTask` | `saveAndFlush`. Refuses a duplicate `(sessionId, clOrdId)` |
| 500 | `PublishOrderEventTask` | Conditional on a persisted order. Appends `NEW_ORDER` and records the event version |

A new order is therefore published as **UNACK**: accepted by the OMS and released to the market,
waiting for the venue's acknowledgement. If the pipeline fails, the processor marks the transaction
rollback-only, so a refused create leaves nothing behind, not even the assigned id.

## Lifecycle commands: `OrderLifecycleCommandProcessor`

The FIX-style changes to an existing order share one table-driven pipeline: load → deduplicate →
check version → validate → apply → save → record event. Each command maps to one `LifecycleAction`:

| Command | FIX meaning | Action | Target state | Cancel state | Event | Closes open qty | `rejectReason` |
|---|---|---|---|---|---|---|---|
| `OrderAcceptCmd` | ExecType=0 New | `ACCEPT` | LIVE | — | `ACK` | no | unchanged |
| `OrderRejectCmd` | ExecType=8 Rejected | `REJECT` | REJ | — | `REJ` | yes | **set** |
| `OrderCancelCmd` | ExecType=4 Canceled | `CANCEL` | CXL | CXL | `CXL` | yes | unchanged |
| `OrderCancelRequestCmd` | 35=F from the client | `CANCEL_REQUEST` | — | PCXL | `CXL_REQUEST` | no | **cleared** |
| `OrderCancelRejectCmd` | 35=9 | `CANCEL_REJECT` | — | REJ | `CXL_REJ` | no | **set** |
| `OrderExpireCmd` | ExecType=C | `EXPIRE` | EXP | — | `EXP` | yes | unchanged |
| `OrderCloseCmd` | administrative or end of day | `CLOSE` | CLOSED | — | `CLOSE` | yes | unchanged |

The `text` field from the client is never touched. Only `rejectReason`, the venue's latest refusal,
follows the rule in the last column.

Tasks and preconditions:

- `LoadOrderTask` (50) loads the order with `findLockedByOrderId`, a row lock. Concurrent commands on
  one order therefore run one after the other instead of racing for the next version. It also
  remembers the loaded state for the event's `changes` diff.
- `DeduplicateCommandTask` (75) and `CheckExpectedVersionTask` (80) are described in
  [Command Intake and Dispatch](command-processing.md).
- `ValidateLifecycleActionTask` (100) checks:
  - `ACCEPT` only from **UNACK**. FILLED→LIVE exists in the machine, but only for busts.
  - `REJECT`, `CANCEL`, `EXPIRE` and `CLOSE`: the state-machine transition must be valid.
  - `CANCEL_REQUEST` only when the order is LIVE, `leavesQty > 0`, and the cancel state allows PCXL.
  - `CANCEL_REJECT` when the order is not CLOSED and the cancel state allows REJ. A pending cancel
    survives expiry.

  Each precondition stops holding once its action has been applied. That is a second idempotency
  guard on top of `commandId`.
- `ApplyLifecycleActionTask` (300) applies the action. For actions that close the open quantity it
  sets `leavesQty` to 0. For `ACCEPT` it stamps the market-ack SLA checkpoint.
- `SaveOrderTask` (400) saves the order, then the appender records the event.

A refusal (unknown order, action not allowed, duplicate) is a result, so the transaction rolls back
with no trace. An optimistic-locking conflict is rethrown, because a retry can succeed.

## Fills: `ExecutionCommandProcessor`

An `ExecutionCreateCmd` carries one venue execution (`execId`, `lastQty`, `lastPx`, instrument, …).
The processor loads the order **under its row lock** before the pipeline starts. A fill must name an
existing order: an unknown `orderId` throws `IllegalArgumentException`.

| Order | Task | What it does |
|---|---|---|
| 75 | `DeduplicateCommandTask` | Refuses a `commandId` already applied to the order |
| 80 | `CheckExpectedVersionTask` | Optional version guard |
| 100 | `ValidateExecutionTask` | orderId, execId, lastQty > 0, lastPx > 0. The instrument (symbol or securityId) must not contradict the order's (SPEC-0069). The order must be **LIVE** |
| 200 | `CalculateOrderQuantitiesTask` | Computes `cumQty`, `leavesQty` and `avgPx` (below) |
| 300 | `DetermineOrderStateTask` | `leavesQty == 0` → FILLED, else stays LIVE |
| 400 | `PersistExecutionTask` | Refuses a redelivered `(orderId, execId)`. Stores the resulting `cumQty`/`leavesQty` on the execution, as a FIX ExecutionReport carries them |
| 500 | `UpdateOrderTask` | Writes the new quantities and state to the order |
| 600 | `PublishExecutionEventTask` | `appendExecutionEvent` with `PARTIAL_FILL` or `FILL`. Stages the order and the execution |
| 700 | `ProjectTask` | Runs projections, such as the order-execution projection that stages `OrderExecution` to `oms_order_executions`. See [Query API, Metamodel and Projections](query-api-and-projections.md) |

### Quantity maths

- `cumQty = previous cumQty + lastQty`. A fill that would make `cumQty > orderQty` is refused.
- `leavesQty = orderQty − cumQty`.
- `avgPx = (Σ stored fills' lastQty × lastPx + this fill's) / cumQty`. It is summed from stored fills
  (`sumNotionalByOrderId`) rather than kept as a running average, so it stays exact.

Every quantity and price uses `decimal(18,8)` (SPEC-0039):

- Quantities use `RoundingMode.UNNECESSARY`. Sums of inputs at that scale never need rounding, so
  any rounding would be a bug and fails loudly instead.
- `avgPx` is a quotient and uses `HALF_EVEN`.

A partial fill leaves the order LIVE. LIVE→LIVE is deliberately not a transition, so
`DetermineOrderStateTask` only consults the state machine when the state actually changes. An earlier
version asked anyway, and partial fills were dropped as a result.

If the pipeline fails, the transaction is rolled back. A concurrency failure is rethrown
(`PipelineResults.rethrowConcurrencyFailure`), so Kafka retries it instead of acknowledging a refusal.

## Busts, corrections and whacks

`OrderEventAppender.appendExecutionLifecycleEvent(order, execId, event, command)` records
`EXEC_BUST` (FIX ExecType H), `EXEC_CORRECT` (G) or `EXEC_WHACK` (an operator's manual cancel)
(SPEC-0044):

- It checks the execution's status transition before writing anything, so a second bust of the same
  execution is a `StateTransitionException`.
- It appends one order event that names the execution, and records the reversal on the execution
  row.
- It stages an `OrderExecution` carrying the reversal's ExecType under the order's key, so consumers
  see the reversal after the fill it reverses.

The caller must already have adjusted the order's quantities and state. The FILLED→LIVE transition
exists for a bust that reopens quantity. `OrderReplayService.executionsAt` excludes busted fills.

**Current status:** `ExecutionBustCmd` and `ExecutionWhackCmd` exist as Avro schemas, but the
command API has no processor for them. On Kafka they are dead-lettered as unsupported, and only tests
call the appender method today. SPEC-0030 tracks the full feature.

## Expiry and end of day

`EndOfDayScheduler` runs two jobs on its **own thread**, not on Spring's shared scheduler, which
also drains the outbox. Only the instance holding the `SCHEDULER` leadership runs them (see
[Persistence, Partitioning and Archiving](persistence-and-archiving.md)):

- **GTD expiry**, every `oms.end-of-day.gtd-poll-interval-ms` (1 min). `OrderExpiryService` expires
  GTD orders whose `expireTime` has passed.
- **End of day**, daily at `oms.end-of-day.time` in `oms.end-of-day.zone` (default `17:00`
  `America/New_York`). There is no trading calendar. `EndOfDayService.run(cutoff)` does two steps:
  1. Expires the DAY orders still open, including orders with no time in force, which is the FIX
     default.
  2. Closes every FILLED/CXL/REJ/EXP order whose last event is before the cutoff, plus those just
     expired. An order changed after the cutoff waits for the next end of day.

Each expiry or close is an `OrderExpireCmd` or `OrderCloseCmd`, dispatched through `CommandDispatcher`
with `CommandOrigin.scheduler(...)` and principal `oms-core:end-of-day`. The command id is derived
from the order and the day, for example `EOD-<orderId>-<yyyyMMdd>`, so a rerun, or a run that overlaps
a leadership change, is refused as a duplicate. One order's failure never stops the run.

Metrics:

- `oms.end-of-day.orders{step=expire|close}` counts applied changes.
- `oms.end-of-day.failures{step=…}` counts failures, which are retried on the next run.

Disable both jobs with `oms.end-of-day.enabled=false`.

## Who sends these commands

In the local stack, the [Exchange Simulator](../services/exchange-simulator.md) plays the venue. It
sends `OrderAcceptCmd`, `ExecutionCreateCmd`, `OrderRejectCmd`, `OrderCancelCmd` and
`OrderCancelRejectCmd` on the `commands` topic in reaction to each `OrderMessage`. Clients, such as
the [OMS UI](../services/oms-ui.md), send `OrderCreateCmd` and `OrderCancelRequestCmd` over REST.

## Tests

In `oms-core/src/test/java/org/example/oms/integration`:

- `OrderLifecycleIntegrationTest`, `OrderCommandQueryIntegrationTest`.
- `ExecutionLifecycleIntegrationTest`, `FillWriteSetIntegrationTest`.
- `ExchangeWorkflowIntegrationTest`, `ExecutionInstrumentIntegrationTest`.
- `DecimalPrecisionIntegrationTest`.
- `OrderExpiryCloseIntegrationTest`, `EndOfDayIntegrationTest`.

State machines are covered in `common/state/*Test`.
