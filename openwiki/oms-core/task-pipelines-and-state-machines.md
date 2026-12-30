---
type: framework
title: Task Pipelines and State Machines
description: The small in-house framework that oms-core processors are built on. Task pipelines run Spring task beans in their declared order over a shared context and turn failures into results. Generic state machines validate order, cancel and execution-status transitions. The page also covers how processors turn pipeline failures into rollbacks, refusals, faults or retries.
tags: [oms-core, framework, orchestration, task-pipeline, state-machine, transactions]
sources:
  - id: openwiki-source-b5d5082cbd3109d64ca4c292
    resource: repo://oms-core/src/main/java/org/omslab/common/orchestration/Task.java
  - id: openwiki-source-6062764016eef66f1fc49783
    resource: repo://oms-core/src/main/java/org/omslab/common/orchestration/TaskContext.java
  - id: openwiki-source-475c2f0ba709b13a1131a696
    resource: repo://oms-core/src/main/java/org/omslab/common/orchestration/TaskOrchestrator.java
  - id: openwiki-source-02813ce0994474d9b26d7697
    resource: repo://oms-core/src/main/java/org/omslab/common/orchestration/TaskPipeline.java
  - id: openwiki-source-a13b376639d35464eb6341fb
    resource: repo://oms-core/src/main/java/org/omslab/common/state/CancelStateMachineConfig.java
  - id: openwiki-source-7da356582e6b947fbd88a404
    resource: repo://oms-core/src/main/java/org/omslab/common/state/ExecutionStatusMachineConfig.java
  - id: openwiki-source-d7e3827f3d63dbd16f1e7c0c
    resource: repo://oms-core/src/main/java/org/omslab/common/state/OrderStateMachines.java
  - id: openwiki-source-6413da16dca282f67cff9f26
    resource: repo://oms-core/src/main/java/org/omslab/common/state/StateMachine.java
  - id: openwiki-source-e5d385b62beba00ee1406469
    resource: repo://oms-core/src/main/java/org/omslab/core/model/OrderTaskContext.java
  - id: openwiki-source-ca683493d30712e7860111b7
    resource: repo://oms-core/src/main/java/org/omslab/core/service/command/OrderCreateCommandProcessor.java
  - id: openwiki-source-d4dabec570a638103e98a27a
    resource: repo://oms-core/src/main/java/org/omslab/core/service/execution/ExecutionCommandProcessor.java
  - id: openwiki-source-495046133dd998b5ee85a443
    resource: repo://oms-core/src/main/java/org/omslab/core/service/execution/ExecutionLifecycleCommandProcessor.java
  - id: openwiki-source-c6a362327677b4d36ada6db6
    resource: repo://oms-core/src/main/java/org/omslab/core/service/lifecycle/OrderLifecycleCommandProcessor.java
  - id: openwiki-source-54b6e181fed2063793d13762
    resource: repo://oms-core/src/main/java/org/omslab/core/service/PipelineResults.java
  - id: openwiki-source-5d9413fe471502adb2f51b2f
    resource: repo://oms-core/src/main/java/org/omslab/core/service/place/OrderPlaceCommandProcessor.java
generated: { by: "claude-code", at: "2026-12-28T18:47:55.067Z" }
verified:
  - by: openwiki/0.11.0
    at: 2026-12-30T17:27:07.520Z
---

# Task Pipelines and State Machines

Two generic building blocks live in `org.omslab.common` inside oms-core:

- **`common.orchestration`**: a task pipeline runner.
- **`common.state`**: an enum-based state machine.

Every command processor composes them. The flows built on them are described in
[Order Lifecycle and Execution Processing](order-and-execution-flows.md).

## Task orchestration

### Building blocks

| Type | Role |
|---|---|
| `Task<T extends TaskContext>` | A Spring bean with `TaskResult execute(T)`, and `getName()` (defaults to the class name). It has no order of its own. May throw `TaskExecutionException` |
| `ConditionalTask<T>` | A `Task` with `shouldExecute(context)` and `getSkipReason(context)`. If `shouldExecute` is false, the task is reported `SKIPPED`, not run |
| `TaskContext` | A string-keyed value map plus a metadata map, shared by every task in a run |
| `OrderTaskContext` | oms-core's typed subclass: `order`, `execution`, `command`, `receivedTime`, `lifecycleAction`, `event`, the calculated `cumQty`/`leavesQty`/`avgPx`/`newOrderState`, `errorMessage`, and the `duplicateCommand` flag. Set them with `markValidationFailed(msg)` and `markDuplicate(msg)` |
| `TaskResult` | Status `SUCCESS`, `FAILED`, `SKIPPED` or `WARNING`, plus a message and an optional exception |
| `TaskPipeline<T>` | Named task list. `TaskPipeline.of(name, tasks…)` declares the tasks in the order they run and stops on the first failure. An empty pipeline, a null task or a task listed twice is refused |
| `TaskOrchestrator` | Runs a pipeline and returns a `PipelineResult` with the task results, success flag and duration. Wraps the run and each task in Micrometer observations (see below) |

### Execution semantics

`TaskOrchestrator.execute(pipeline, context)`:

1. Checks the declaration, then runs the tasks in exactly the order they were declared (SPEC-0108).
2. For a `ConditionalTask` whose `shouldExecute` is false, records `SKIPPED`.
3. **Converts every exception into a `FAILED` result.** A `TaskExecutionException` or any other
   exception thrown by a task becomes a failed result. It is never propagated. A `null` result counts
   as success.
4. With `stopOnFailure`, stops at the first failure.
5. Returns a `PipelineResult`. `success` is false if any task failed.

The orchestrator never throws for a failed task, so **the processor decides what a failure means**.
That is the one rule every processor must follow.

### Tracing and metrics (SPEC-0082)

Each run is an `oms.pipeline` observation and each task reached an `oms.task` observation inside
it. Below the command's entry span (HTTP `POST /api/command/execute` or Kafka `commands process`)
and the processor's `@Observed` span, a trace therefore shows:

```mermaid
flowchart LR
  entry["entry span HTTP POST or Kafka commands process"] --> proc["processor span oms.order-lifecycle-processor.process"]
  proc --> pipe["pipeline OrderLifecyclePipeline oms.order_id, oms.correlation_id, oms.command_type"]
  pipe --> t1["task LoadOrderTask"]
  pipe --> t2["task ValidateLifecycleActionTask"]
  pipe --> t3["task ... RippleToParentTask"]
```

- **Span names**: `pipeline <name>` and `task <name>`. A failed task marks its span and the
  pipeline's as errors, also when it failed with a result rather than an exception
  (`TaskFailureException` is created only to carry the message; it is never thrown).
- **Attributes**: the context supplies them. `OrderTaskContext.lowCardinalityObservationKeys()`
  adds `oms.command_type` (also a metric tag); `highCardinalityObservationKeys()` adds
  `oms.order_id` and `oms.correlation_id` as span attributes only, never metric tags.
- **Timers**: `oms.pipeline` tagged `oms.pipeline`, `outcome` (`success`/`failure`) and
  `error`; `oms.task` tagged `oms.pipeline`, `oms.task`, `outcome` and `error`. In Mimir they appear
  as `oms_pipeline_*` and `oms_task_*`, in milliseconds.

The processors' `@Observed` names are `oms.order-create-processor.process`,
`oms.order-place-processor.process`, `oms.execution-processor.process`,
`oms.execution-lifecycle-processor.process` and `oms.order-lifecycle-processor.process`. See
[Observability](../operations/observability.md).

### What processors do with a failed pipeline

The processors are `OrderCreateCommandProcessor`, `OrderPlaceCommandProcessor`,
`OrderLifecycleCommandProcessor`, `ExecutionCommandProcessor` and
`ExecutionLifecycleCommandProcessor`. Each is `@Transactional`, runs its pipeline inside the dispatcher's
transaction, and on failure calls `PipelineResults.rollBackAndRethrowFault`, which separates a
**refusal** from a **fault** (SPEC-0134):

1. **It marks the transaction rollback-only.** Earlier tasks may already have written rows, such as a
   persisted execution. Without this, those rows would commit while the caller is told the command
   was refused. A refused command must leave no trace.
2. **It rethrows a concurrency failure:** any Spring `ConcurrencyFailureException` in a failed task's
   cause chain, such as a lost event-version race, a lock timeout or a deadlock. Returned as a result,
   a Kafka command would be acknowledged and lost. Thrown, it becomes a REST 409 or a Kafka retry.
3. **It throws a fault:** any other exception a task failed with, except a duplicate command, as
   `PipelineFaultException` with the original as its cause. REST answers 500. Kafka retries or
   dead-letters the record as the original exception requires.
4. **It returns for a refusal:** a task said no with `TaskResult.failed(name, message)`, or the command
   is a duplicate. The processor then answers with an unsuccessful result:
   - `PipelineResults.isDuplicate` reports a duplicate if the context was marked, or a
     `DuplicateCommandException` is in a cause chain (the unique-key race).
   - `refusalReason` picks the message: the context's error, then the duplicate's message, then the
     first failed task's message.

`CommandDispatcher` turns the processor result into Applied, Refused or Unsupported. See
[Command Intake and Dispatch](command-processing.md).

### Writing a new task

- Implement `Task<OrderTaskContext>` as a `@Component` and add it to the processor's `pipeline()` method
  at the place where it must run. That method is the only statement of the order. The usual sequence is
  load, deduplicate, check the version, validate, calculate, persist, record the event, fan out or
  project, and the ripple to the parent always last.

  The pipelines as built:

  | Processor | Tasks |
  |---|---|
  | Create | `CheckExpectedVersion` → `ValidateOrder` → `AssignOrderId` → `AssignExpireTime` → `SetOrderState` → `PersistOrder` → `PublishOrderEvent` |
  | Place | `PlaceOrder` (root lock) → `DeduplicateCommand` → `CheckExpectedVersion` → `ValidatePlacement` → `BuildMarketOrder` → `SetOrderState` → `PersistOrder` → `PublishOrderEvent` → `RecordPlacement` |
  | Order lifecycle | `LoadOrder` (root lock) → `DeduplicateCommand` → `CheckExpectedVersion` → `ValidateLifecycleAction` → `ApplyLifecycleAction` → `SaveOrder` → `PublishOrderEvent` → `FanOutToChildren` → `RippleToParent` |
  | Fill | (root lock) → `DeduplicateCommand` → `DeduplicateExecution` → `CheckExpectedVersion` → `ValidateExecution` → `CalculateOrderQuantities` → `DetermineOrderState` → `PersistExecution` → `UpdateOrder` → `PublishExecutionEvent` → `Project` → `RippleToParent` |
  | Execution lifecycle | (root lock) → `DeduplicateCommand` → `CheckExpectedVersion` → `ValidateExecutionLifecycle` → `ApplyExecutionLifecycle` → `RecordExecutionLifecycle` → `Project` → `RippleToParent` |

- Report a business refusal with `context.markValidationFailed(msg)` and return
  `TaskResult.failed(...)`. Do not throw for a refusal.
- Let infrastructure exceptions propagate, or wrap them in `TaskExecutionException`. The orchestrator
  records them and the processor throws them on.
- Update the expected sequence in `CommandPipelineSequenceTest`.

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

**Order state.** Two configurations in `OrderStateMachineConfig`, drawn as state diagrams on
[Order Lifecycle and Execution Processing](order-and-execution-flows.md):

```text
product() (market orders, SPEC-0029)      client() (client orders, leg CLI, SPEC-0022)
NEW -> UNACK                               NEW -> LIVE
UNACK -> LIVE | REJ | EXP                  LIVE -> FILLED | CXL | EXP | CLOSED
LIVE -> FILLED | CXL | REJ | EXP | CLOSED  FILLED -> LIVE (bust) | CLOSED
FILLED -> LIVE (bust) | CLOSED             CXL | EXP -> CLOSED
CXL | REJ | EXP -> CLOSED                  CLOSED is terminal
```

Obtain it through `OrderStateMachines.forOrder(order)`, a Spring bean: an order with leg `CLI` gets
the client machine, every other order the product machine. Processors never build a machine
themselves.

**Cancel state.** `CancelStateMachineConfig` (SPEC-0044) is orthogonal to the order state. It runs
over `Node`, which adds `NONE` for an order with no cancel activity, because `CancelState` is a
contract enum and cannot gain that value:

```text
NONE | REJ | CXL | PMOD -> PCXL   (cancel request; refused while one is pending)
PCXL -> REJ | CXL                 (venue refused / cancelled)
NONE -> CXL                       (unsolicited cancel)
NONE | REJ -> PMOD                (replace request, SPEC-0023)
PMOD -> REJ | NONE                (venue refused / replaced)
```

Rules about the order itself stay in `ValidateLifecycleActionTask`: a cancel request needs a LIVE
order with open quantity, a cancel reject needs a non-CLOSED order, a replace needs a working order,
and only one cancel or replace may be pending.

**Execution status.** `ExecutionStatusMachineConfig` (SPEC-0044):

```text
APPLIED -> BUSTED | CORRECTED
CORRECTED -> BUSTED
BUSTED (terminal)
```

`OrderEventAppender` consults it before recording a bust, correction or whack. A repeated bust is
therefore refused rather than applied twice.

## Tests

Under `oms-core/src/test/java/org/omslab/common`:

- `orchestration/TaskOrchestratorTest`, `TaskPipelineTest`, `TaskContextTest`, `TaskResultTest`.
- `orchestration/TaskOrchestratorObservationTest` and the oms-core integration test
  `PipelineTracingIntegrationTest` for spans and timers.
- `state/StateMachineTest`, `OrderStateMachineConfigTest`, `CancelStateMachineConfigTest`,
  `ExecutionStatusMachineConfigTest`, `OrderStateMachinesTest`.

`CommandPipelineSequenceTest` holds each processor's task sequence, `PipelineDeclarationGuardTest` checks
how pipelines are declared, and `PipelineResultsTest` covers refusal versus fault.

The processors' rollback behaviour is covered by the integration tests listed in
[Order Lifecycle and Execution Processing](order-and-execution-flows.md).
