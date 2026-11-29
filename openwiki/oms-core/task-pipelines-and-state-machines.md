---
type: framework
title: Task Pipelines and State Machines
description: The small in-house framework that oms-core processors are built on. Task pipelines run ordered Spring task beans over a shared context and turn failures into results. Generic state machines validate order, cancel and execution-status transitions. The page also covers how processors turn pipeline failures into rollbacks, refusals or retries.
tags: [oms-core, framework, orchestration, task-pipeline, state-machine, transactions]
verified:
  - by: openwiki/0.5.1
    at: 2026-11-28T15:24:01.330Z
sources:
  - id: openwiki-source-8b8a36ffb76385b8c55016ff
    resource: repo://oms-core/src/main/java/org/example/common/orchestration/Task.java
  - id: openwiki-source-c4e26acda2c6e5edb40ccf88
    resource: repo://oms-core/src/main/java/org/example/common/orchestration/TaskOrchestrator.java
  - id: openwiki-source-6804cd854a8568fb5e8b99ba
    resource: repo://oms-core/src/main/java/org/example/common/orchestration/TaskPipeline.java
  - id: openwiki-source-b62308a49a00f1d219ba9088
    resource: repo://oms-core/src/main/java/org/example/common/state/CancelStateMachineConfig.java
  - id: openwiki-source-5180b138e89efe5956d4122a
    resource: repo://oms-core/src/main/java/org/example/common/state/ExecutionStatusMachineConfig.java
  - id: openwiki-source-212caad889268b2652773fea
    resource: repo://oms-core/src/main/java/org/example/common/state/OrderStateMachines.java
  - id: openwiki-source-5c9300ef737b5e0a25f737e4
    resource: repo://oms-core/src/main/java/org/example/common/state/StateMachine.java
  - id: openwiki-source-1bcb9e7d847c4fe66c524d74
    resource: repo://oms-core/src/main/java/org/example/oms/service/command/OrderCreateCommandProcessor.java
  - id: openwiki-source-908912703312ebb7126706e8
    resource: repo://oms-core/src/main/java/org/example/oms/service/execution/ExecutionCommandProcessor.java
  - id: openwiki-source-4d0d5e21ebbfcb329b4b9301
    resource: repo://oms-core/src/main/java/org/example/oms/service/lifecycle/OrderLifecycleCommandProcessor.java
  - id: openwiki-source-73d7543c3df5ef916cb73c4f
    resource: repo://oms-core/src/main/java/org/example/oms/service/PipelineResults.java
generated: { by: "claude-code", at: "2026-11-28T15:24:01.330Z" }
---

# Task Pipelines and State Machines

Two generic building blocks live in `org.example.common` inside oms-core:

- **`common.orchestration`**: a task pipeline runner.
- **`common.state`**: an enum-based state machine.

Every command processor composes them. The flows built on them are described in
[Order Lifecycle and Execution Processing](order-and-execution-flows.md).

## Task orchestration

### Building blocks

| Type | Role |
|---|---|
| `Task<T extends TaskContext>` | A Spring bean with `TaskResult execute(T)`, `getName()` (defaults to the class name) and `getOrder()` (lower runs first, default 0). May throw `TaskExecutionException` |
| `ConditionalTask<T>` | A `Task` with `shouldExecute(context)` and `getSkipReason(context)`. If `shouldExecute` is false, the task is reported `SKIPPED`, not run |
| `TaskContext` | A string-keyed value map plus a metadata map, shared by every task in a run |
| `OrderTaskContext` | oms-core's typed subclass: `order`, `execution`, `command`, `receivedTime`, `lifecycleAction`, `event`, the calculated `cumQty`/`leavesQty`/`avgPx`/`newOrderState`, `errorMessage`, and the `duplicateCommand` flag. Set them with `markValidationFailed(msg)` and `markDuplicate(msg)` |
| `TaskResult` | Status `SUCCESS`, `FAILED`, `SKIPPED` or `WARNING`, plus a message and an optional exception |
| `TaskPipeline<T>` | Named, ordered task list. Builder options `sortByOrder(true)` (sort by `getOrder()`) and `stopOnFailure(true)`, which is the default |
| `TaskOrchestrator` | Runs a pipeline and returns a `PipelineResult` with the task results, success flag and duration. Annotated `@Observed("task.orchestrator.execute")` for tracing |

### Execution semantics

`TaskOrchestrator.execute(pipeline, context)`:

1. Runs tasks in list order. Processors use `sortByOrder(true)`, so the order is each task's
   `getOrder()`, not the order they were added.
2. For a `ConditionalTask` whose `shouldExecute` is false, records `SKIPPED`.
3. **Converts every exception into a `FAILED` result.** A `TaskExecutionException` or any other
   exception thrown by a task becomes a failed result. It is never propagated. A `null` result counts
   as success.
4. With `stopOnFailure`, stops at the first failure.
5. Returns a `PipelineResult`. `success` is false if any task failed.

The orchestrator never throws, so **the processor decides what a failure means**. That is the one
rule every processor must follow.

### What processors do with a failed pipeline

The processors are `OrderCreateCommandProcessor`, `OrderLifecycleCommandProcessor` and
`ExecutionCommandProcessor`. Each is `@Transactional`, runs its pipeline inside the dispatcher's
transaction, and on failure:

1. **Marks the transaction rollback-only.** Earlier tasks may already have written rows, such as a
   persisted execution. Without this, those rows would commit while the caller is told the command
   was refused. A refused command must leave no trace.
2. **Rethrows a concurrency failure** with `PipelineResults.rethrowConcurrencyFailure`. Only the
   lifecycle and execution processors do this. The create processor works on a brand-new order and
   relies on the `(sessionId, clOrdId)` constraint instead. This applies
   to any Spring `ConcurrencyFailureException` found in a failed task's cause chain: a lost
   event-version race, a lock timeout or a deadlock. Returned as a result, a Kafka command would be
   acknowledged and lost. Thrown, it becomes a REST 409 or a Kafka retry.
3. **Classifies the refusal:**
   - `PipelineResults.isDuplicate` reports a duplicate if the context was marked, or a
     `DuplicateCommandException` is in a cause chain (the unique-key race).
   - `refusalReason` picks the message: the context's error, then the duplicate's message, then the
     first failed task's message.

`CommandDispatcher` turns the processor result into Applied, Refused or Unsupported. See
[Command Intake and Dispatch](command-processing.md).

### Writing a new task

- Implement `Task<OrderTaskContext>` as a `@Component` and choose `getOrder()` relative to the
  neighbouring tasks. The existing convention:

  | Order | Step |
  |---|---|
  | 50 | load |
  | 75 | dedup |
  | 80 | version |
  | 100 | validate |
  | 200–300 | calculate / state |
  | 400 | persist |
  | 500–600 | update / publish |
  | 700 | project |

- Report a business refusal with `context.markValidationFailed(msg)` and return
  `TaskResult.failed(...)`. Do not throw for a refusal.
- Let infrastructure exceptions propagate, or wrap them in `TaskExecutionException`. The orchestrator
  records them and the processor rethrows concurrency failures.
- Add the task to the processor's `buildPipeline()`.

## State machines

### Generic machine

`StateMachineConfig<S>` is built with:

- `addInitialState`, `addTransition(from, to)`, `addTransitions(from, to...)`;
- `addTerminalState`.

`StateMachine<S>` is immutable and thread-safe. It offers:

- `isValidTransition(from, to)` and `transition(from, to)`, which returns an `Optional`;
- `transitionSequence` and `validateSequence` for multi-step paths;
- `getValidTransitions(from)`, `isTerminalState` and `isInitialState`.

An invalid transition raised as `StateTransitionException` becomes a 409
`invalid-state-transition` over REST.

A transition from a state to itself is not valid unless configured. For example, LIVE→LIVE is
absent, which is why a partial fill skips the check.

### The three machines

**Order state.** `OrderStateMachineConfig.product()` (SPEC-0029):

```text
NEW -> UNACK -> LIVE | REJ | EXP
LIVE -> FILLED | CXL | REJ | EXP | CLOSED
FILLED -> LIVE (bust) | CLOSED
CXL | REJ | EXP -> CLOSED          CLOSED is terminal
```

Obtain it through `OrderStateMachines.forOrder(order)`, which is a Spring bean. Every order currently
gets the product configuration. This is the seam where a configuration per leg (parent, venue
child, allocation) will be chosen once order trees exist (SPEC-0022).

**Cancel state.** `CancelStateMachineConfig` (SPEC-0044) is orthogonal to the order state. It runs
over `Node`, which adds `NONE` for an order with no cancel activity, because `CancelState` is a
contract enum and cannot gain that value:

```text
NONE | REJ | CXL | PMOD -> PCXL   (cancel request; refused while one is pending)
PCXL -> REJ                       (venue refused the cancel)
NONE | PCXL -> CXL                (venue cancelled; listed for completeness)
```

Rules about the order itself stay in `ValidateLifecycleActionTask`: a cancel request needs a LIVE
order with open quantity, and a cancel reject needs a non-CLOSED order.

**Execution status.** `ExecutionStatusMachineConfig` (SPEC-0044):

```text
APPLIED -> BUSTED | CORRECTED
CORRECTED -> BUSTED
BUSTED (terminal)
```

`OrderEventAppender` consults it before recording a bust, correction or whack. A repeated bust is
therefore refused rather than applied twice.

## Tests

Under `oms-core/src/test/java/org/example/common`:

- `orchestration/TaskOrchestratorTest`, `TaskContextTest`, `TaskResultTest`.
- `state/StateMachineTest`, `OrderStateMachineConfigTest`, `CancelStateMachineConfigTest`,
  `ExecutionStatusMachineConfigTest`, `OrderStateMachinesTest`.

The processors' rollback behaviour is covered by the integration tests listed in
[Order Lifecycle and Execution Processing](order-and-execution-flows.md).
