# Proposal — SPEC-0108: Declare pipeline task order in one place

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

Ticket goal: declare the task order of each pipeline in one place, and remove the per-task order
numbers and the copied processor result classes, so a pipeline can be read and reviewed as one
sequence. This closes findings C-4 and C-9 of the 2026-12-04 review.

Today the order of each of the five oms-core command pipelines is stated twice, and the two can
disagree:

- Each processor (`OrderCreateCommandProcessor`, `OrderPlaceCommandProcessor`,
  `OrderLifecycleCommandProcessor`, `ExecutionCommandProcessor`, `ExecutionLifecycleCommandProcessor`)
  lists its tasks with `addTask(...)`. It then calls `.sortByOrder(true)`, so the list order is
  ignored.
- The order that actually runs comes from `Task#getOrder()`. 28 task classes each hard-code a
  number: `LoadOrderTask` 50, `DeduplicateCommandTask` 75, `CheckExpectedVersionTask` 80, …,
  `RippleToParentTask` 1000.
- Tasks shared by several pipelines (`CheckExpectedVersionTask`, `PersistOrderTask`,
  `PublishOrderEventTask`, `SetOrderStateTask`, `DeduplicateCommandTask`, `ProjectTask`,
  `RippleToParentTask`, `FanOutToChildrenTask`) carry one number that must fit every pipeline they
  are in. The code comments say so, for example "last in both the lifecycle and the fill pipelines"
  on `RippleToParentTask`.
- Numbers collide: `CalculateOrderQuantitiesTask` and `ApplyExecutionLifecycleTask` are both 200, and
  `UpdateOrderTask` and `RecordExecutionLifecycleTask` are both 500. The result is correct only
  because the sort is stable and the colliding tasks never share a pipeline.
- `ProjectTaskTest` compares two order numbers to protect one sequence.

A reviewer who wants to know the sequence of a pipeline has to open every task class and sort the
numbers in their head. Inserting a task means choosing a free number that fits all pipelines the task
is in. That is how a task ends up silently out of order.

Each processor also declares its own result class (`OrderCreateResult`, `OrderPlaceResult`,
`OrderLifecycleResult`, `ExecutionProcessingResult`, `ExecutionLifecycleResult`). They copy the same
fields (`success`, `duplicate`, `eventVersion`, `orderId`, `errorMessage`) with small differences.
Every consumer (`CommandDispatcher`, `CommandListener`, their tests) has to unpack each one
differently, and a new flow copies the class again.

Docs that teach the numbering: `oms-knowledge-base/framework/task-orchestrator.md`,
`domain/concepts/execution-reporting.md`, `architecture/illustrations/task-orchestration-diagrams.md`
and `oms-core/.../service/execution/README.md`.

If nothing changes, every new task (SPEC-0102 rule-based validation, SPEC-0103 pre-trade limits,
SPEC-0104 calendar checks) adds more numbers. Those tickets are next in the planned order.

## What Changes

- Each pipeline's task sequence is declared once, as one ordered list. The order of that list is
  the order the tasks run. Nothing on a task decides its position any more.
- `Task#getOrder()` and every override of it are removed. `TaskPipeline`'s `sortByOrder` option is
  removed.
- If a pipeline declaration is malformed (empty, a `null` task, or the same task twice), building it
  fails with an error that names the pipeline.
- The five copied processor result classes are replaced by one shared result type. Every processor
  returns it, and every caller reads it the same way.
- What does not change: task sequences, pipeline names, task names, the
  `oms.pipeline`/`oms.task` metrics and spans, HTTP responses, Kafka messages, `order_events` rows and
  refusal reasons.
- No **BREAKING** change to any external contract. Internal Java callers of the old result classes
  (CommandDispatcher, CommandListener, tests) are migrated in this ticket.

## Scope

### In scope

- The five command pipelines in oms-core listed under Why. The tree tasks
  (`FanOutToChildrenTask`, `RippleToParentTask`) are included where those pipelines use them.
- Removing `getOrder()` from `Task` and all implementations, and removing `sortByOrder` from
  `TaskPipeline`.
- A check that rejects a malformed pipeline declaration (empty, `null` task, duplicate task).
- One shared processor result type replacing `OrderCreateResult`, `OrderPlaceResult`,
  `OrderLifecycleResult`, `ExecutionProcessingResult` and `ExecutionLifecycleResult`. Their callers
  and tests are migrated.
- A test per pipeline that pins its exact task-name sequence. It replaces order-number comparisons
  such as the one in `ProjectTaskTest`.
- Updating the knowledge-base pages and the code README listed under Why so they describe the new
  declaration.

### Out of scope

- Routing commands to processors, and the `CommandListener`/`CommandDispatcher` switches. That is
  **SPEC-0106**, which comes earlier in the planned order. This ticket assumes SPEC-0106 is done and
  only changes how the registry's handlers read a processor's result. It does not change routing.
- Kafka error handling and the shared error-policy library (**SPEC-0107**).
- Architecture tests in the build (ArchUnit for P-06/P-09/P-10/P-11) and the coverage report
  (**SPEC-0109**). This ticket's own guard tests are plain JUnit. SPEC-0109 may later fold them into
  its architecture-test suite.
- New tasks, new validation rules or reordered sequences (**SPEC-0102**, **SPEC-0103**,
  **SPEC-0104**). The sequences stay exactly as they run today.
- Changing `TaskOrchestrator` execution semantics (stop-on-failure, conditional tasks, observations),
  `TaskResult`, or `PipelineResults` beyond what the shared result type needs.
- Pipelines in other modules. Only oms-core uses `TaskPipeline` today.

## Acceptance Criteria

- **AC-1** — Given each of the five command pipelines (order create, order place, order lifecycle,
  execution, execution lifecycle), when the pipeline runs with a recording observation handler, then
  the sequence of `task <name>` observations under `pipeline <name>` equals its declared list. Each
  list is pinned in a test and equals today's sorted sequence. For example, the order lifecycle
  pipeline runs LoadOrderTask, DeduplicateCommandTask, CheckExpectedVersionTask,
  ValidateLifecycleActionTask, ApplyLifecycleActionTask, SaveOrderTask, PublishOrderEventTask,
  FanOutToChildrenTask, RippleToParentTask.
- **AC-2** — Given a pipeline declaration with two tasks in a given order, when the declaration is
  reversed and the pipeline runs again, then the tasks run in the reversed order. The declaration
  alone decides the order: no task carries a value that overrides it.
- **AC-3** — Given a pipeline declaration that is empty, contains a `null` task, or contains the same
  task twice, when the pipeline is built, then building fails with an `IllegalArgumentException`
  whose message names the pipeline and the offending task, and nothing runs.
- **AC-4** — Given the oms-core main sources, when a guard test inspects them, then `Task` declares
  no `getOrder` method, no `Task` implementation declares one, `TaskPipeline` has no `sortByOrder`
  option, and no class under `org.example.oms.service` declares its own processor result class other
  than the one shared result type.
- **AC-5** — Given the existing command flows over REST and Kafka (create, place, cancel, replace,
  fill, bust, correct), applied, refused, duplicate, not found and expected-version conflict included,
  when they run after the change, then HTTP status and body, the `order_events` rows and the outbox
  messages are the same as before. Proof: the existing `CommandControllerWebMvcTest`,
  `CommandListenerTest`, `CommandDispatcherTest`, the processor tests and the oms-core
  `integrationTest` suite pass with no change to what they assert. Only the result type they read
  may change.
- **AC-6** — Given a pipeline run after the change, when its metrics are read, then
  `oms_pipeline_*` and `oms_task_*` carry the same `oms_pipeline` and `oms_task` tag values as before
  (pipeline names such as `OrderLifecyclePipeline`, task names as their simple class names).
  `TaskOrchestratorObservationTest` passes unchanged.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-core |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none; `order_events` and outbox payloads unchanged |
| Consumers (oms-ui, downstream) | none; HTTP and Kafka behaviour unchanged. Internal: CommandDispatcher (or the SPEC-0106 registry), CommandListener and their tests read the shared result type |
| Knowledge base | `framework/task-orchestrator.md` (ordering section and examples), `domain/concepts/execution-reporting.md` (task ordering), `architecture/illustrations/task-orchestration-diagrams.md` (`getOrder()` in class diagram); also `oms-core/src/main/java/org/example/oms/service/execution/README.md` |

## Open Questions

- [resolved] Where does "one place" live: one central class that declares every pipeline, or one
  ordered list next to each processor? → assumption: one ordered list per pipeline, declared where
  the pipeline is assembled. The design may centralise them. Either way the list is the only source
  of order, and moving it later is cheap.
- [resolved] Should the shared result type keep flow-specific payloads (the `Order` and `Execution`
  objects on fills, the market order id on place, the action on lifecycle commands)? → assumption:
  yes. It keeps the common fields (success, duplicate, not found, order id, entity id, event version,
  error message) plus what callers read today. The design picks the shape. The internal Java type is
  cheap to change.
- [resolved] Does this need SPEC-0106 first? → assumption: yes, as planned (0107, 0106, 0108). The
  registry's per-command handlers are where the five result classes are unpacked today, so this
  ticket only simplifies those handlers. If SPEC-0106 slips, the same migration applies to
  `CommandDispatcher#route` instead.
- [resolved] Should the guard in AC-4 be an ArchUnit rule? → assumption: no. A plain JUnit
  reflection test is enough here, and SPEC-0109 owns adding ArchUnit.
