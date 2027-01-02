---
aliases: [oms-framework/task-orchestration-framework_spec, architecture/illustrations/task-orchestration-diagrams, illustrations/task-orchestration-diagrams]
type: Specification
title: "Task Orchestrator and Pipelines"
description: "The task pipeline framework and the five command pipelines of oms-core: which task runs in which order for create, place, lifecycle, fill and bust commands, refusals versus faults, tracing, and how to add a task."
tags: [task-orchestration, pipeline, command-processing, tasks, observability]
status: stable
updated: "2027-01-02T08:08:37Z"
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/common/orchestration/TaskOrchestrator.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/common/orchestration/TaskPipeline.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/common/orchestration/TaskResult.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/model/OrderTaskContext.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/PipelineResults.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/ProcessorResult.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/OrderLifecycleCommandProcessor.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/CommandPipelineSequenceTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/PipelineResultsTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/TaskFaultPropagationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/common/orchestration/TaskOrchestratorTest.java"
relations:
  decidedBy: [ADR-004]
---
# Task Orchestrator and Pipelines

A command processor does its work as a pipeline: a fixed list of small tasks that share one context. The
orchestrator runs them in order and stops at the first that fails. The whole pipeline runs in the command's
transaction, on one thread.

## The framework

The classes are in `org.omslab.common.orchestration` and know nothing about orders.

| Class | Role |
|---|---|
| `Task` | One step: `execute(context)` returns a `TaskResult`. Its name is its class name |
| `ConditionalTask` | A task with a precondition; it is skipped when the precondition is false |
| `TaskContext` | The data the tasks share |
| `TaskPipeline` | A named, ordered list of tasks: `TaskPipeline.of(name, tasks…)` |
| `TaskOrchestrator` | Runs a pipeline and returns a `PipelineResult` |
| `TaskResult` | `SUCCESS`, `SKIPPED`, `WARNING` or `FAILED`, with a message or an exception |

Tasks are Spring components without state. What one task finds out, it leaves in the context for the next. The
context of every command pipeline is `OrderTaskContext`: the command, the order, the execution, the target
state, the calculated quantities and the event.

## The five pipelines

Each processor declares its pipeline in one method, `pipeline()`. This is the one of the lifecycle commands,
from `OrderLifecycleCommandProcessor.java`:

```java
return TaskPipeline.of("OrderLifecyclePipeline",
        loadOrderTask,
        deduplicateCommandTask,
        checkExpectedOrderVersionTask,
        validateLifecycleActionTask,
        applyLifecycleActionTask,
        saveOrderTask,
        publishOrderEventTask,
        fanOutToChildrenTask,
        rippleToParentTask);
```

`CommandPipelineSequenceTest` pins the order of the tasks in all five.

| Processor | Pipeline | Commands |
|---|---|---|
| `OrderCreateCommandProcessor` | `OrderCreationPipeline` | `OrderCreateCmd` |
| `OrderPlaceCommandProcessor` | `OrderPlacementPipeline` | `OrderPlaceCmd` |
| `OrderLifecycleCommandProcessor` | `OrderLifecyclePipeline` | Accept, reject, cancel, replace, expire and close commands |
| `ExecutionCommandProcessor` | `ExecutionProcessingPipeline` | `ExecutionCreateCmd` |
| `ExecutionLifecycleCommandProcessor` | `ExecutionLifecyclePipeline` | `ExecutionBustCmd`, `ExecutionWhackCmd`, `ExecutionCorrectCmd` |

## Tasks of each pipeline

The tasks in the order they run. Every name ends in `Task` in the code.

| Step | Create | Place | Lifecycle | Fill | Bust, whack, correct |
|---|---|---|---|---|---|
| 1 | CheckExpectedOrderVersion | PlaceOrder | LoadOrder | DeduplicateCommand | DeduplicateCommand |
| 2 | ValidateOrder | DeduplicateCommand | DeduplicateCommand | DeduplicateExecution | CheckExpectedOrderVersion |
| 3 | AssignOrderId | CheckExpectedOrderVersion | CheckExpectedOrderVersion | CheckExpectedOrderVersion | ValidateExecutionLifecycle |
| 4 | AssignExpireTime | ValidatePlacement | ValidateLifecycleAction | ValidateExecution | ApplyExecutionLifecycle |
| 5 | SetOrderState | BuildMarketOrder | ApplyLifecycleAction | CalculateOrderQuantities | RecordExecutionLifecycle |
| 6 | PersistOrder | SetOrderState | SaveOrder | DetermineOrderState | StageOrderExecution |
| 7 | PublishOrderEvent | PersistOrder | PublishOrderEvent | PersistExecution | RippleToParent |
| 8 | | PublishOrderEvent | FanOutToChildren | UpdateOrder | |
| 9 | | RecordPlacement | RippleToParent | PublishExecutionEvent | |
| 10 | | | | StageOrderExecution | |
| 11 | | | | RippleToParent | |

- **Locking.** Placement and lifecycle lock the order tree in their first task. The two execution processors
  lock it before the pipeline starts.
- **Publishing.** `PublishOrderEventTask` and `PublishExecutionEventTask` append to the
  [event log](event-log.md) and stage outbox rows. They send nothing to Kafka.
- **Trees.** `FanOutToChildrenTask` and `RippleToParentTask` carry a change through the
  [order tree](../domain/concepts/order-tree.md).

## Error Handling

A failed pipeline is either a refusal or a fault, and the difference decides everything that follows.

| | Refusal | Fault |
|---|---|---|
| What the task does | Returns `TaskResult.failed(name, message)` | Throws, or returns a failure with an exception |
| Meaning | A business rule says no | Something broke, or another command got in between |
| Processor | Returns an unsuccessful `ProcessorResult` | Throws |
| Database | Rolled back | Rolled back |
| REST | 400, 404 or 409 | 409 or 500 |
| Kafka | Not retried | Retried or dead-lettered |

A `DuplicateCommandException` is the exception to the rule: it counts as a refusal, because the command was
already applied. When it names another order than the command does, it is a
[conflict](../architecture/concepts/idempotence.md#same-id-other-content). `PipelineResults.refused` tells the two apart.

The orchestrator catches what a task throws and puts it in the result. So every processor calls
`PipelineResults.rollBackAndRethrowFault(result)` first when a pipeline did not succeed. It marks the
transaction for rollback, throws a concurrency failure on as it is, and wraps any other fault in a
`PipelineFaultException` that names the pipeline and the task. It returns only for a refusal.

Never turn an unexpected exception into `TaskResult.failed(name, message)`. The command would then count as
refused by a rule and never be retried.

## Processor result

A processor answers the dispatcher with a `ProcessorResult`.

| Field | Meaning |
|---|---|
| `success` | The command was applied |
| `duplicate` | The order had already applied this command id |
| `alreadyApplied` | The fact was already stored, for example a fill with a known execution id |
| `conflict` | The id that the command reuses with other content |
| `notFound` | The order does not exist (placement only) |
| `orderId`, `resultId`, `orderVersion` | What was created or changed, and the version of the order after it |
| `errorMessage` | Why it was refused |

## Tracing and metrics

The orchestrator records one observation per pipeline and one per task. Each becomes a span and a timer.

| Observation | Span name | Outcomes |
|---|---|---|
| `oms.pipeline` | `pipeline <name>` | success, failure |
| `oms.task` | `task <name>` | success, failure, skipped, warning |

The pipeline span carries the command type and the order id. The dashboard **OMS Pipeline** shows durations per
task. See [Observability](../infrastructure/observability.md) and
[Logging and Tracing](../architecture/patterns/logging-and-tracing.md).

## Adding a task

1. Write a stateless Spring component that implements `Task<OrderTaskContext>`, in the package of its pipeline.
2. Return a failed result with a clear message to refuse. Let exceptions go through.
3. Add it to `pipeline()` of its processor. Checks come before writes, and the event comes after the order is
   saved.
4. Update `CommandPipelineSequenceTest` and the table above. Test the task on its own and in an integration
   test.

Do not call Kafka, HTTP or another service from a task: the transaction and the order lock are open. What must
be fetched first belongs before the transaction, as the reference price does (`ReferencePricePrefetch`).

## Related

- [Core Architecture](core-architecture.md), [Validation](validation-engine.md), [Error Handling](exception-handling.md)
- [Transaction Handling](../architecture/patterns/transaction-handling.md)
