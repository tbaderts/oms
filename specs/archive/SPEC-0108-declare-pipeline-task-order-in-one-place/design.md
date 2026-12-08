# Design — SPEC-0108: Declare pipeline task order in one place

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

**Task framework** (`oms-core/src/main/java/org/example/common/orchestration/`):

- `Task<T>` declares `execute`, `getName()` (default: simple class name) and `getOrder()` (default 0).
- `TaskPipeline<T>` is a mutable holder (`name`, `List<Task<T>> tasks`, `stopOnFailure`,
  `sortByOrder`) with two fluent styles. `create(name).addTask(..)` is used by the framework
  tests; `builder(name)…build()` is used by the processors. `build()` sorts by `getOrder()` when
  `sortByOrder` is true. Nothing validates the task list.
- `TaskOrchestrator#execute` runs `pipeline.getTasks()` in list order. It opens an `oms.pipeline`
  observation (contextual name `pipeline <name>`, key `oms.pipeline`) and an `oms.task` child per task
  (`task <name>`, key `oms.task` = `Task#getName()`).

**The five command pipelines.** Each processor's private `buildPipeline()` adds tasks and calls
`.sortByOrder(true).stopOnFailure(true).build()`, and is called once per command. 27 task classes
override `getOrder()`. Sorting the declared lists by those numbers gives the sequences below. In all
five pipelines the declared list order already equals the sorted order, so removing the sort changes
no sequence:

| Pipeline name | Processor | Sequence that runs today |
|---|---|---|
| `OrderCreationPipeline` | `service/command/OrderCreateCommandProcessor` | CheckExpectedVersionTask, ValidateOrderTask, AssignOrderIdTask, AssignExpireTimeTask, SetOrderStateTask, PersistOrderTask, PublishOrderEventTask |
| `OrderPlacementPipeline` | `service/place/OrderPlaceCommandProcessor` | PlaceOrderTask, DeduplicateCommandTask, CheckExpectedVersionTask, ValidatePlacementTask, BuildMarketOrderTask, SetOrderStateTask, PersistOrderTask, PublishOrderEventTask, RecordPlacementTask |
| `OrderLifecyclePipeline` | `service/lifecycle/OrderLifecycleCommandProcessor` | LoadOrderTask, DeduplicateCommandTask, CheckExpectedVersionTask, ValidateLifecycleActionTask, ApplyLifecycleActionTask, SaveOrderTask, PublishOrderEventTask, FanOutToChildrenTask, RippleToParentTask |
| `ExecutionProcessingPipeline` | `service/execution/ExecutionCommandProcessor` | DeduplicateCommandTask, CheckExpectedVersionTask, ValidateExecutionTask, CalculateOrderQuantitiesTask, DetermineOrderStateTask, PersistExecutionTask, UpdateOrderTask, PublishExecutionEventTask, ProjectTask, RippleToParentTask |
| `ExecutionLifecyclePipeline` | `service/execution/ExecutionLifecycleCommandProcessor` | DeduplicateCommandTask, CheckExpectedVersionTask, ValidateExecutionLifecycleTask, ApplyExecutionLifecycleTask, RecordExecutionLifecycleTask, ProjectTask, RippleToParentTask |

**The five result classes.** Each is a nested Lombok `@Builder @Getter` class of its processor:

| Class | Fields |
|---|---|
| `OrderCreateResult` | success, duplicate, eventVersion, order, orderId, errorMessage, executionTimeMs, tasksExecuted/Succeeded/Failed/Skipped |
| `OrderPlaceResult` | success, duplicate, notFound, clientOrderId, marketOrderId, eventVersion, errorMessage |
| `OrderLifecycleResult` | success, duplicate, eventVersion, orderId, action (`LifecycleAction`), errorMessage |
| `ExecutionProcessingResult` | success, duplicate, eventVersion, errorMessage, executionTime, order, execution, taskResults |
| `ExecutionLifecycleResult` | success, duplicate, orderId, execId, action (`ExecutionLifecycleAction`), eventVersion, errorMessage |

`CommandDispatcher#route` unpacks each one differently. After SPEC-0106 these branches are the
registry entries' handlers. Fields nobody reads: `executionTimeMs`, `tasks*`, `executionTime`.
`taskResults` is read only for the fill refusal's fallback message (`firstFailure(…, "Execution
processing failed")`). Tests that use the classes: `CommandControllerWebMvcTest`,
`CommandListenerTest`, `CommandDispatcherTest`, `OrderLifecycleCommandProcessorTest`,
`TestCommands`, `OrderLifecycleIntegrationTest`, `OrderVersionIntegrationTest`,
`PublishedEventSequenceIntegrationTest`. Most integration tests use `var result = processor.process(…)`
and read only `isSuccess()`, `getOrderId()` and `getEventVersion()`.

Tests that pin order numbers: `CheckExpectedVersionTaskTest` (`assertEquals(80, task.getOrder())`) and
`ProjectTaskTest` (`ProjectTask.getOrder() > PublishExecutionEventTask.getOrder()`).
`TaskOrchestratorTest#testExecuteEmptyPipeline` and `#testPipelineExecutionTime` run an empty
pipeline. `TaskOrchestratorObservationTest` builds pipelines with `create(name).addTasks(…).stopOnFailure(true)`.
Those pipelines are non-empty and have distinct tasks.

**Closest existing example:** the processors' own `buildPipeline()` methods. The new declaration is
the same builder chain without the sort. `PipelineResults` (`org.example.oms.service`) is the sibling
for the shared result type: a helper shared by all five processors that already sits next to them.

**Knowledge read:** `framework/task-orchestrator.md`, `domain/concepts/execution-reporting.md`
(task ordering), `architecture/illustrations/task-orchestration-diagrams.md`, the approved proposals
of SPEC-0106 (registry) and SPEC-0102/0103/0104 (they add tasks after this ticket).

### Assumptions about earlier tickets (implementation order 0107 → 0106 → 0108)

- **A1 (SPEC-0106 done).** A command registry exists in oms-core with one entry per command type.
  Each entry has a handler that calls its processor and turns the processor's result into a
  `CommandDispatch` ("how its result becomes a `CommandDispatch`", 0106 What Changes). The handler
  bodies keep today's `route` logic: messages, `created` flag and refusal ids. This ticket changes
  only how those handlers read the result. The registry's class and handler signature are whatever
  0106 implemented, so this design names them "the registry's handlers". If 0106 has not landed,
  the same edits apply to `CommandDispatcher#route` (proposal, Open Questions).
- **A2 (SPEC-0106).** The static `supports()` / `orderIdOf()` methods of the lifecycle processors
  are already gone. This ticket does not touch them.
- **A3 (SPEC-0107).** It changes only Kafka error handling in the listener. Nothing here depends on it.

## Approach

Two independent changes in oms-core, in two steps that each leave the build green.

### Step 1 — the declared list is the order

**`Task`**: delete `getOrder()`. Delete every override (27 task classes) together with its
order comment.

**`TaskPipeline`** (`common/orchestration/TaskPipeline.java`):

- Remove the `sortByOrder` field, `sortByOrder(boolean)` on the pipeline and on `Builder`, and the
  sort in `build()`. Remove the `Comparator` import.
- Add `public TaskPipeline<T> validate()`. It checks the list and returns `this`. It throws
  `IllegalArgumentException` when:
  - the list is empty → `Pipeline 'OrderLifecyclePipeline' declares no tasks`;
  - an entry is `null` → `Pipeline 'OrderLifecyclePipeline': task at position 3 is null` (1-based);
  - the same task **instance** appears twice →
    `Pipeline 'OrderLifecyclePipeline' declares SaveOrderTask twice (positions 6 and 8)`.
  Duplicates are found by identity (an `IdentityHashMap`). Tasks are Spring singletons, so listing a
  task twice means the same instance twice. Identity also does not depend on `getName()`, which
  test mocks may leave `null`. The task is named by `getName()`, falling back to the class's simple
  name when that returns `null`.
- `build()` (pipeline and `Builder`) becomes `return validate();`. Assembling a malformed pipeline
  fails right there.
- Add `@SafeVarargs public static <T extends TaskContext> TaskPipeline<T> of(String name, Task<T>... tasks)`:
  `create(name).addTasks(tasks).build()`, with `stopOnFailure` true (the default). This is the form
  the processors use. Each declaration is one expression that lists the sequence.
- Class Javadoc: "Tasks run in the order they were added. The declaration is the only source of
  order."
- `create`, `addTask`, `addTasks` and `stopOnFailure` stay. `TaskOrchestratorObservationTest` and
  `TaskOrchestratorTest` use them, and the observation test must pass unchanged (AC-6).

**`TaskOrchestrator#execute`**: the first statement is `pipeline.validate();`, before the log line
and the observation. A pipeline assembled with `create()` and never `build()`-ed still cannot run
malformed. A malformed pipeline throws, and no task, observation or metric is recorded (AC-3
"nothing runs").

**The five processors.** Each private `buildPipeline()` becomes one public method:

```java
/** The OrderLifecyclePipeline, in the order its tasks run. The only place that order is declared. */
public TaskPipeline<OrderTaskContext> pipeline() {
    return TaskPipeline.of("OrderLifecyclePipeline",
            loadOrderTask,
            deduplicateCommandTask,
            checkExpectedVersionTask,
            validateLifecycleActionTask,
            applyLifecycleActionTask,
            saveOrderTask,
            publishOrderEventTask,
            fanOutToChildrenTask,
            rippleToParentTask);
}
```

- The lists are exactly the "runs today" column above.
- `process` calls `orchestrator.execute(pipeline(), context)`.
- The method is public so that the sequence test (AC-1) can run each declaration directly. It is
  still built per command, as today. That allocates one list of at most 10 tasks.
- The constructors are not touched: the same fields and `@RequiredArgsConstructor`.
  `OrderLifecycleCommandProcessorTest`'s explicit `new …(…)` keeps compiling.
- In `OrderCreateCommandProcessor`, `OrderLifecycleCommandProcessor` and
  `ExecutionLifecycleCommandProcessor`, the inline FQNs of the task fields (`org.example.oms.service.tree.RippleToParentTask`,
  `…command.tasks.CheckExpectedVersionTask`, …) become imports while the field lines are edited.

**Order-number tests**: delete `CheckExpectedVersionTaskTest`'s `getOrder` assertion and
`ProjectTaskTest`'s comparison (at line 80). The pinned sequence in the new
`CommandPipelineSequenceTest` replaces them. `TaskOrchestratorTest#testExecuteEmptyPipeline` and
`#testPipelineExecutionTime` become one test that asserts the empty pipeline is rejected
(`assertThrows(IllegalArgumentException.class, …)`). The timing assertion moves to the single-task
test. An empty pipeline is now malformed by AC-3.

### Step 2 — one shared result type

New class `oms-core/src/main/java/org/example/oms/service/ProcessorResult.java`, next to
`PipelineResults`:

```java
package org.example.oms.service;

/** What a command processor did with one command: the one result type all five processors return. */
@Value
@Builder
public class ProcessorResult {
    /** The command was applied; false for every refusal. */
    boolean success;
    /** Refused because the order already applied the command's commandId (SPEC-0046). */
    boolean duplicate;
    /** Refused because the order the command names does not exist (placement answers 404, SPEC-0022). */
    boolean notFound;
    /** The order the command addresses. Applied create: the new order. Refused create: null. */
    String orderId;
    /** The id the API reports: the new order (create), the market order (place), the execution
     *  (fill, bust, whack, correct: the correcting execution) or the order (order lifecycle). */
    String resultId;
    /** The version of the event the command appended, when applied. */
    Long eventVersion;
    /** Why it was refused; null when applied. */
    String errorMessage;
    /** The lifecycle action applied (LifecycleAction or ExecutionLifecycleAction); null otherwise. */
    Enum<?> action;
    /** The order after the command, for create and fill; null otherwise. */
    Order order;
    /** The execution recorded, for a fill; null otherwise. */
    Execution execution;
}
```

- The getters keep today's names (`isSuccess`, `isDuplicate`, `isNotFound`, `getOrderId`,
  `getEventVersion`, `getErrorMessage`, `getAction`, `getOrder`, `getExecution`). Callers that
  read the result through `var` compile unchanged.
- `resultId` mirrors `CommandDispatch.Applied#resultId`.
- `@Value` makes the class final. Mockito's inline mock maker (the default in Mockito 5) can still
  mock it, but tests should build results with `builder()` instead.

How each processor fills it (values identical to what the handlers produce today):

| Processor | Applied | Refused |
|---|---|---|
| OrderCreate | orderId = resultId = `context.getOrder().getOrderId()`, eventVersion, order | orderId = **null** (the assigned id was rolled back; today the handler already passes null), duplicate, errorMessage = `refusalReason(result, context, null)` |
| OrderPlace | orderId = `command.getOrderId()` (client order), resultId = market order id, eventVersion = `CLIENT_EVENT_VERSION` | orderId = client order, duplicate, notFound, errorMessage |
| OrderLifecycle | orderId = resultId = orderId, action, eventVersion | orderId, action, duplicate, errorMessage |
| Execution (fill) | orderId = `context.getOrder().getOrderId()`, resultId = `context.getExecution().getExecId()`, eventVersion, order, execution | orderId = `execution.getOrderId()` (= the command's `execution.orderId`, today's `orderIdOf`), duplicate, errorMessage = `refusalReason(result, context, "Execution processing failed")` |
| ExecutionLifecycle | orderId, resultId = correcting exec id or the exec id, action, eventVersion | orderId, resultId = exec id, action, duplicate, errorMessage |

- The fill fallback moves into the processor. `PipelineResults.refusalReason` already falls back to
  the first failed task's message, then to its `fallback` argument. That is the same chain as the
  handler's `firstFailure(taskResults, "Execution processing failed")`, so the reason text is
  unchanged.
- The dropped fields are `executionTimeMs`, `tasks*`, `executionTime` and `taskResults`. No main
  code reads them. `OrderCreateCommandProcessor#logPipelineResult` keeps logging the counts from
  `PipelineResult`. The handlers no longer need `CommandDispatcher#firstFailure`, which is removed
  if nothing else uses it.

**Callers.** Every processor's `process` returns `ProcessorResult`. The five nested classes are
deleted. Every registry handler (A1) reads the same fields: `isSuccess`, `getOrderId`,
`getResultId`, `getEventVersion`, `isDuplicate`, `isNotFound`, `getErrorMessage`, and `getAction`
only for the message text. Each handler keeps its own message text and `created` flag. They are the
only per-type difference left, and they belong to the registry entry. The fill handler then reads
`getOrderId()` / `getResultId()` instead of `getOrder().getOrderId()` /
`getExecution().getExecId()`. The values are the same.

**Tests migrated (type and setup only, assertions untouched):**

- `CommandControllerWebMvcTest`, `CommandDispatcherTest`, `CommandListenerTest`: `XResult.builder()`
  → `ProcessorResult.builder()`. Field renames: `clientOrderId` → `orderId`, `marketOrderId`/`execId`
  → `resultId`. `CommandListenerTest` drops `.executionTimeMs(5)` (no such field any more).
  `CommandListenerTest#executionCreate_isDelegatedWithItsHeader` replaces its mocked result and the
  `getOrder()`/`getExecution()` stubs with `ProcessorResult.builder().success(true).orderId("ORD-1").resultId("EX-1")`.
  `CommandDispatcherTest`'s fill case sets `orderId`/`resultId` in the same way.
- `OrderLifecycleCommandProcessorTest`, `TestCommands#applyFill`, `OrderLifecycleIntegrationTest`,
  `OrderVersionIntegrationTest`, `PublishedEventSequenceIntegrationTest`: declared types →
  `ProcessorResult`.

```mermaid
flowchart LR
  subgraph Registry[SPEC-0106 registry entry handler]
    H[call processor → ProcessorResult → CommandDispatch]
  end
  H --> P1[OrderLifecycleCommandProcessor.process]
  P1 -->|"pipeline(): TaskPipeline.of(name, t1..tn)"| O[TaskOrchestrator.execute]
  O -->|validate, then run in list order| T[tasks]
  P1 -->|ProcessorResult| H
```

**What-Changes → where:**

| Proposal bullet | Where |
|---|---|
| Sequence declared once, list order = run order | `pipeline()` in each of the five processors; `TaskPipeline` without sort |
| `getOrder()` and `sortByOrder` removed | `Task`, 27 task classes, `TaskPipeline` + `Builder` |
| Malformed declaration fails, naming the pipeline | `TaskPipeline#validate` via `build()`/`of()` and `TaskOrchestrator#execute` |
| One shared result type | `org.example.oms.service.ProcessorResult`; five nested classes deleted |
| Callers read it the same way | registry handlers (A1), tests listed above |
| Nothing observable changes | same lists, same names; see AC-5/AC-6 tests |

## Contract Changes

None. Only internal Java types change: no OpenAPI path or schema, no Avro schema, no generated class.

## Data & Persistence

None. No entity, table or Liquibase changelog changes. The `order_events` rows, `orders` state and
`command_log` rows written by each flow are unchanged, because the task sequences are unchanged.

## Events & Messaging

None. The same events are appended in the same order by the same tasks. The outbox rows and Kafka
messages are identical. Consumer idempotency (`DeduplicateCommandTask`, unique
`(order_id, command_id)`) is untouched and keeps its position in every pipeline.

## Domain, State & Orchestration

- **State machine:** no transition changes.
- **Pipelines:** the steps are unchanged (table in Context). What changes is where their order
  comes from: the declaration in `pipeline()`, with no task able to override it.
- **New failure mode:** a malformed pipeline declaration throws `IllegalArgumentException` from
  `TaskPipeline#build`/`of` or `TaskOrchestrator#execute`.
  - This is a programming error, not a command refusal. The five declarations are constants, so it
    can surface only through a code change, and `CommandPipelineSequenceTest` fails the build first.
  - If it ever reached runtime, it would surface as a command failure: REST 500 through the existing
    handler, Kafka retry then DLT, and a FAILED `command_log` row through the dispatcher's existing
    `catch (RuntimeException)`.
  - No new error response is defined.
- **Validation and refusal reasons:** unchanged (P-13). Each processor computes `errorMessage` exactly
  as today. The fill fallback moves from the handler into the processor and gives the same text.

## Alternatives & Decisions

- **D1 (main) — One ordered list per pipeline, in its processor's `pipeline()` method.**
  - *Rejected:* a central `CommandPipelines` `@Configuration` declaring five `TaskPipeline<OrderTaskContext>`
    beans.
  - It would put all sequences in one file, but all five beans share one generic type and need
    `@Qualifier`s. Every processor constructor would change, and with it
    `OrderLifecycleCommandProcessorTest`'s set-up.
  - Today the sequence sits next to the code that reads the context those tasks fill, and a
    reviewer reads the two together.
  - The SPEC-0106 registry is already the central index of commands → processors, and
    `CommandPipelineSequenceTest` lists all five sequences side by side.
  - Moving the declarations later is cheap (proposal Open Questions).
- **D2 — Validate in `build()`/`of()` and again at `TaskOrchestrator#execute`.**
  - *Rejected:* validate only in `build()`. Then a pipeline assembled with `create()` (framework
    tests, future callers) could still run malformed.
  - *Rejected:* make `TaskPipeline` immutable with `of()` as its only constructor. That breaks
    `TaskOrchestratorObservationTest`, which AC-6 requires to pass unchanged.
- **D3 — Duplicates by instance identity**, not by `getName()`.
  - Spring tasks are singletons, so identity catches a task listed twice.
  - Name equality would wrongly reject unstubbed mocks whose `getName()` returns `null`.
  - Two distinct instances with the same name cannot arise from Spring wiring.
- **D4 — Build the pipeline per command, as today**.
  - *Rejected:* caching it in a field. That needs a non-final field or `@PostConstruct`, which
    `new`-constructed processors in unit tests would skip.
  - The cost is one list allocation and an O(n) identity check with n ≤ 10, which is negligible next
    to the database round trips.
  - The startup-failure benefit of caching is covered by the sequence test, which builds every
    declaration in `./gradlew test`.
- **D5 — Shared result as a Lombok `@Value @Builder` class with neutral field names**
  (`orderId`, `resultId`), not a sealed interface of five records.
  - Five records would keep five shapes and five ways to read them, which is the problem C-9 names.
  - A Java `record` would rename the accessors (`success()` vs `isSuccess()`) and churn every
    integration test that reads results through `var`.
  - `action` is typed `Enum<?>` so that both lifecycle enums fit without a third type. Handlers
    compare it by identity (`== LifecycleAction.ACCEPT`) and print it with `toString()`, as today.
- **D6 — Guard tests are plain JUnit reflection plus Spring's classpath scanner**
  (`ClassPathScanningCandidateComponentProvider`, already on the classpath through spring-context).
  - No ArchUnit: SPEC-0109 owns that and may fold these guards in.
  - No new dependency and no build change (P-17).

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| A sequence silently changes while the numbers are removed | Every declared list already equals today's sorted order (verified for all five). `CommandPipelineSequenceTest` pins each sequence by task name, and the integration suite (AC-5) runs every flow end to end |
| A handler reads a renamed field and builds a different `CommandDispatch` (wrong id in `command_log` or in the response) | The table above fixes each field's value per processor. `CommandDispatcherTest`, `CommandControllerWebMvcTest`, `CommandListenerTest` and `CommandLogIntegrationTest` keep their assertions on ids, versions and messages |
| A refused create now reports `orderId = null` where the old result carried the rolled-back id | No caller reads it: the handler already passes `null` on refusal. Every test that reads `getOrderId()` after a create does so on success |
| The fill refusal message changes when the fallback moves | `refusalReason` with the fallback gives the same chain as `firstFailure`. any existing assertion on that text (dispatcher, controller and integration tests) stays unchanged |
| `validate()` in `execute` breaks a framework test that runs an empty pipeline | Only `TaskOrchestratorTest`'s two empty-pipeline tests do, and they are rewritten (above). `TaskOrchestratorObservationTest` uses non-empty, distinct pipelines and stays unchanged |
| Parallel tickets (0102/0103/0104) insert tasks using order numbers | They come after this ticket in the implementation order, so they add a task by inserting it into the `pipeline()` list and extending the pinned sequence in `CommandPipelineSequenceTest`. The knowledge-base page says so |
| SPEC-0106's handler shape differs from A1 | The change is local to the handler bodies (read `ProcessorResult` fields). It applies equally to `CommandDispatcher#route` |

## Test Strategy

All new tests are unit tests in `test` (no Docker), following `delivery/testing.md`.

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit | `org.example.oms.service.CommandPipelineSequenceTest#orderCreationPipelineRunsItsDeclaredSequence`, `#orderPlacementPipelineRunsItsDeclaredSequence`, `#orderLifecyclePipelineRunsItsDeclaredSequence`, `#executionProcessingPipelineRunsItsDeclaredSequence`, `#executionLifecyclePipelineRunsItsDeclaredSequence` (new) | Each processor is built with `@InjectMocks` and one Mockito mock per dependency. Task mocks (inline mock maker, so `getClass()` is the real task class) have `getName()` → real method and `execute` → `TaskResult.success(name)`; `ConditionalTask` mocks have `shouldExecute` → true. `TaskOrchestrator` uses an `ObservationRegistry` with a recording handler (as in `TaskOrchestratorObservationTest`). `orchestrator.execute(processor.pipeline(), new OrderTaskContext())` records one `pipeline <name>` observation with the expected pipeline name. Its child `task …` contextual names, in order, equal the pinned list, which is the "runs today" column, e.g. LoadOrderTask … RippleToParentTask for `OrderLifecyclePipeline` |
| AC-2 | unit | `org.example.common.orchestration.TaskPipelineTest#declarationOrderAloneDecidesExecutionOrder` (new) | Two recording tasks A, B: `TaskPipeline.of("P", a, b)` runs A then B; `TaskPipeline.of("P", b, a)` runs B then A (execution order captured in a list). `Task` has no `getOrder` to override (AC-4 guard) |
| AC-3 | unit | `TaskPipelineTest#rejectsEmptyDeclaration`, `#rejectsNullTask`, `#rejectsSameTaskTwice`, `#orchestratorRefusesMalformedPipelineBeforeRunningAnything` (new); `TaskOrchestratorTest#rejectsEmptyPipeline` (rewritten from the two empty-pipeline tests) | `of`/`builder().build()` throw `IllegalArgumentException`. The message contains the pipeline name, plus "position N is null" or the task name and both positions. For a `create(...)`-assembled pipeline with a duplicate, `TaskOrchestrator#execute` throws, the task's `execute` is never called and the recording handler saw no observation |
| AC-4 | unit | `org.example.oms.service.PipelineDeclarationGuardTest#taskDeclaresNoGetOrder`, `#noTaskImplementationDeclaresGetOrder`, `#taskPipelineHasNoSortByOrder`, `#processorsShareOneResultType` (new) | Reflection: `Task.class` declares no `getOrder`. Every class under `org.example` assignable to `Task` (found with Spring's classpath scanner, interfaces and abstract types included) declares no zero-argument `getOrder`. `TaskPipeline` and `TaskPipeline.Builder` declare no `sortByOrder`. For every class under `org.example.oms.service` whose name ends in `CommandProcessor`: no nested class whose name ends in `Result`, and every public `process` method returns `ProcessorResult`. The five old class names no longer load (`Class.forName` throws) |
| AC-5 | web-mvc / unit / integration | Existing `CommandControllerWebMvcTest`, `CommandListenerTest`, `CommandDispatcherTest`, `OrderLifecycleCommandProcessorTest`, and the oms-core `integrationTest` suite (incl. `OrderLifecycleIntegrationTest`, `EventSourcingIntegrationTest`, `CommandLogIntegrationTest`, `CommandLogKafkaIntegrationTest`, `PublishedEventSequenceIntegrationTest`, `OrderVersionIntegrationTest`, `ExecutionLifecycleIntegrationTest`, `ExchangeWorkflowIntegrationTest`) | Unchanged assertions on HTTP status/body, `order_events` rows, outbox messages and `command_log` rows for create, place, cancel, replace, fill, bust, correct, including applied, refused, duplicate, not found and expected-version conflict. Only the result type and builder field names in the set-up change (listed under Approach) |
| AC-6 | unit | Existing `org.example.common.orchestration.TaskOrchestratorObservationTest` (unchanged); `CommandPipelineSequenceTest` (above) | The `oms.pipeline` key equals the pipeline names (`OrderLifecyclePipeline`, …) and the `oms.task` key equals the tasks' simple class names, as recorded by the meter handler. The observation test passes without edits |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract touched |
| P-02 | Specification before code, generated models only | n/a | `ProcessorResult` is an internal service type, not an API or message model; no OpenAPI/Avro model is hand-written |
| P-03 | Never edit generated code | comply | No file under `build/generated` is touched |
| P-04 | Contracts evolve compatibly | n/a | No OpenAPI or Avro change |
| P-05 | Every state change is recorded in the event log | comply | Task sequences, and so every `order_events` append, are unchanged; proven by the AC-5 integration suite |
| P-06 | Kafka only through the transactional outbox | comply | Publishing tasks and their position are unchanged; no new producer |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change |
| P-08 | Concurrency and idempotency are explicit | comply | `DeduplicateCommandTask` / `CheckExpectedVersionTask` keep their positions (pinned by AC-1); `rethrowConcurrencyFailure` and optimistic locking untouched |
| P-09 | Commands and queries stay separate | n/a | Command side only; no query code changes |
| P-10 | State transitions go through the state machine and task pipeline | comply | Transitions still run through the same pipelines; the pipeline order is now explicit and validated |
| P-11 | Layering and conventions | comply | Changes stay in `org.example.common.orchestration` and `org.example.oms.service.*`; Lombok `@Value @Builder` like the classes it replaces; constructor injection unchanged; follows the existing `buildPipeline()` and `PipelineResults` patterns |
| P-12 | Jackson 3 only | n/a | No serialization code touched |
| P-13 | Errors and validation follow the framework specs | comply | Refusal reasons and Problem+JSON responses unchanged; malformed pipeline is a programming error surfaced through the existing exception path, nothing swallowed |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC has a named test (Test Strategy); new sequence/guard/pipeline tests are written before removing the numbers |
| P-15 | Observability | comply | `oms.pipeline`/`oms.task` names, tags and spans unchanged (AC-6); processors keep their SLF4J logs with orderId |
| P-16 | Security | n/a | No input boundary, secret or entitlement involved |
| P-17 | Simplicity and dependencies | comply | Net removal of code (27 overrides, sort option, 5 classes); no new dependency or build change (D6) |
| P-18 | Modules build standalone | comply | oms-core only; `./gradlew check` in oms-core covers unit and integration tests |
| P-19 | Documentation follows behaviour | comply | KB pages and the execution README updated in this ticket (below) |

## Knowledge Base Updates

- `oms-knowledge-base/framework/task-orchestrator.md`:
  - remove `getOrder()` from the `Task` listing and `sortByOrder` from `TaskPipeline` and its
    examples;
  - replace the ordering section with "the declaration is the order", showing `TaskPipeline.of(...)`
    and the validation rules (empty, null, duplicate → `IllegalArgumentException`);
  - add how to insert a task: edit the processor's `pipeline()` list and the pinned sequence in
    `CommandPipelineSequenceTest`;
  - mention `ProcessorResult` as what processors return.
- `oms-knowledge-base/domain/concepts/execution-reporting.md`: replace "Task Ordering: sorted by
  `getOrder()` value (100 … 600)" with the declared `ExecutionProcessingPipeline` sequence. Drop the
  `getOrder()` overrides from its code samples.
- `oms-knowledge-base/architecture/illustrations/task-orchestration-diagrams.md`: remove `getOrder()`
  and `sortByOrder` from the class diagram, and add `validate()`.
- `oms-core/src/main/java/org/example/oms/service/execution/README.md`: drop the "(Order: NNN)"
  suffixes; state that the sequence is declared in `ExecutionCommandProcessor#pipeline()`.
- `openwiki/` pages are generated and not hand-edited (P-19).
