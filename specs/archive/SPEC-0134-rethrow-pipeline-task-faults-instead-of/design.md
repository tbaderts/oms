# Design — SPEC-0134: Rethrow pipeline task faults instead of refusing commands

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

All paths below are under `oms-core/src/main/java/org/example/`.

**How a failed task travels today.**

1. `common/orchestration/TaskOrchestrator.java`, `executeTask(Task, T)`: catches
   `TaskExecutionException` and `Exception`, logs each at ERROR with the stack trace and returns
   `TaskResult.failed(taskName, exception)`. A task that refuses returns
   `TaskResult.failed(taskName, message)`, which carries no exception.
2. The five processors run their pipeline and handle `!result.isSuccess()` each in their own way:

   | Processor | Rollback | Rethrows | Extra log |
   |---|---|---|---|
   | `oms/service/command/OrderCreateCommandProcessor` | `TransactionAspectSupport…setRollbackOnly()` | nothing | WARN |
   | `oms/service/place/OrderPlaceCommandProcessor` | same | `PipelineResults.rethrowConcurrencyFailure` | WARN |
   | `oms/service/lifecycle/OrderLifecycleCommandProcessor` | guarded `markRollbackOnly()` | same | WARN |
   | `oms/service/execution/ExecutionCommandProcessor` | unguarded | same | WARN, and ERROR `Task failed: …` per failed task in `logPipelineResult` |
   | `oms/service/execution/ExecutionLifecycleCommandProcessor` | guarded | same | WARN |

3. `oms/service/PipelineResults.java` holds `rethrowConcurrencyFailure`, `isDuplicate` and
   `refusalReason`. A `DuplicateCommandException` in a task's cause chain is the one exception that
   means a refusal (SPEC-0046).
4. `oms/service/command/CommandDispatcher.java`: an unsuccessful result is logged `REFUSED`; a
   `RuntimeException` is logged `FAILED` (in `REQUIRES_NEW`) and rethrown.
5. `oms/config/CommandListener.java`, `handle`: acknowledges a refusal and counts `refused`;
   rethrows a `RuntimeException` and counts `failed`. `KafkaConsumerConfig.commandErrorHandler`
   then applies `ErrorClassifier` (oms-kafka-errors) and `CommandBackOffs`.
6. `oms/api/CommandController.java` answers a refusal with `400`/`404`/`409`.
   `oms/api/GlobalExceptionHandler.java` maps exceptions: `IllegalArgumentException` → `400`,
   `DataIntegrityViolationException`, `StateTransitionException`, `DuplicateCommandException` and
   `ConcurrencyFailureException` → `409`, any other `Exception` → `500` (`urn:oms:error:internal`).

**Tasks that catch, log and wrap.** `PersistOrderTask`, `PublishOrderEventTask`
(`service/command/tasks`), `PersistExecutionTask`, `UpdateOrderTask`, `PublishExecutionEventTask`
and `ProjectTask` (`service/execution/tasks`) each catch `Exception`, log it at ERROR and throw a
`TaskExecutionException` around it. `PersistOrderTask` also turns every
`DataIntegrityViolationException` into the refusal "Duplicate order for sessionId=… and clOrdId=…".

**Throw sites in the five pipelines** (all read for this design):

| Site | What it guards | Reachable by a well-formed command? | After this ticket |
|---|---|---|---|
| `DetermineOrderStateTask`, `ApplyExecutionLifecycleTask`: "Invalid state transition" | the state machine, after `ValidateExecutionTask` / `ValidateExecutionLifecycleTask` passed | no | fault |
| `DetermineOrderStateTask`, `UpdateOrderTask`, `ProjectTask`, `FanOutToChildrenTask`, `RippleToParentTask`, `ApplyExecutionLifecycleTask`: a value missing from the context; the `orElseThrow()` calls in `RecordExecutionLifecycleTask`, `RecordPlacementTask`, `BuildMarketOrderTask`, `ValidatePlacementTask`, `ValidateLifecycleActionTask`, `ValidateExecutionLifecycleTask` | task order | no | fault |
| `FanOutToChildrenTask`: "a replace fans out its price, and none was given"; "market order … cannot go from cancel state …" | `ValidateLifecycleActionTask` refuses both first (`replaceProblem`, `childAwaitingAnswer`) | no | fault |
| `RippleToParentTask`: "placeQty … would fall below zero" | tree bookkeeping | no | fault |
| `PendingRequestResolver`: `IllegalStateException` "cancel state … is not allowed" | cancel state machine | no | fault |
| `OrderEventAppender.recordExecutionLifecycle`: `IllegalArgumentException` "No execution …", `StateTransitionException` | `ValidateExecutionLifecycleTask` refuses both first | no | fault |
| `OrderEventAppender.append…`: `OptimisticLockingFailureException` | lost race for the version | yes, by a concurrent command | unchanged: rethrown as itself |
| `OrderEventAppender.append…`: `DuplicateCommandException` | unique `(order_id, command_id)` | yes, by a redelivery | unchanged: refusal |

No site is reachable by a well-formed command, so no task has to be changed from throwing to
refusing. The proposal's first assumption holds.

*Corrected after the independent review (2026-12-17):* the table lists the sites that throw in
code; it misses the database. A command that is valid by its contract can still fail there: the
command API and the Avro commands put no maximum length on `sessionId`, `clOrdId`, `text`,
`execId` or `lastMkt`, and the columns are `VARCHAR(255)`. An over-long value fails the insert
with a `DataIntegrityViolationException` that is not the unique constraint. Before this ticket
that was a refusal with a wrong reason ("Duplicate order", or the fill's "Failed to persist");
now it is a fault, as AC-8 asks: REST answers `500`, and Kafka retries it for the retry window
before the dead letter, holding the partition. The fix is input validation at the boundary, which
changes the contract and is not this ticket's goal: SPEC-0150.

**Closest example.** `PipelineResults.rethrowConcurrencyFailure` (SPEC-0027) and its tests
`PipelineResultsTest` and `OrderLifecycleCommandProcessorTest#optimisticLockConflict_isRethrownSoTheCallerCanRetry`:
this ticket adds the sibling for every other exception.

**Read:** `framework/task-orchestrator.md`, `framework/exception-handling.md`,
`architecture/patterns/kafka-messaging.md`, `architecture/patterns/transaction-handling.md`,
`architecture/patterns/logging-and-tracing.md`, and the review page.

## Approach

```mermaid
flowchart TD
  T[task throws] --> O[TaskOrchestrator: one ERROR line, TaskResult.failed with the exception]
  R[task refuses: TaskResult.failed with a message] --> P
  O --> P[processor: PipelineResults.rollBackAndRethrowFault]
  P -->|ConcurrencyFailureException in the chain| C[thrown as itself: 409 / retried without limit]
  P -->|DuplicateCommandException in the chain, or no exception| F[returns: the processor builds the refusal as today]
  P -->|any other exception| X[PipelineFaultException: 500 / error policy, FAILED row]
```

**1. `PipelineFaultException`** (new, `oms/service/PipelineFaultException.java`, next to
`DuplicateCommandException`):

```java
/** A pipeline task failed on something that is not a business rule (SPEC-0134). */
public class PipelineFaultException extends RuntimeException {
    private final String pipelineName;
    private final String taskName;

    public PipelineFaultException(String pipelineName, String taskName, Exception cause) {
        super(taskName + " of " + pipelineName + " failed: " + cause.getMessage(), cause);
        …
    }
}
```

The cause is the exception the task result carries, unchanged.

**2. `PipelineResults`** gets the one entry point every processor calls:

```java
/** For a pipeline that did not succeed: rolls the command back and throws a fault on. Returns only for a refusal. */
public static void rollBackAndRethrowFault(PipelineResult result) {
    markRollbackOnly();                 // guarded by isActualTransactionActive(), as the lifecycle processor does today
    rethrowConcurrencyFailure(result);  // unchanged
    rethrowFault(result);
}

/** Throws the first failed result that carries an exception without a DuplicateCommandException in its cause chain. */
static void rethrowFault(PipelineResult result) { … throw new PipelineFaultException(result.getPipelineName(), taskResult.getTaskName(), failure); }
```

`isDuplicate`, `refusalReason` and `rethrowFault` share one private cause-chain walk. The orphaned
Javadoc block above `isDuplicate` moves back onto `rethrowConcurrencyFailure`.

**3. The five processors** replace their own rollback and rethrow lines with
`PipelineResults.rollBackAndRethrowFault(result)` as the first statement of the
`!result.isSuccess()` branch. Their private `markRollbackOnly()` helpers are deleted where no other
caller is left (`OrderLifecycleCommandProcessor` and `ExecutionLifecycleCommandProcessor` keep theirs
only if the refusals before the pipeline still use it). The WARN refusal line of each processor now
follows the call, so it is written for refusals only. `ExecutionCommandProcessor.logPipelineResult`
loses its `Task failed: …` ERROR loop; its refusal line becomes
`"ExecutionProcessingPipeline refused orderId={}, execId={}: {}"` with the reason.
The comments in the create and execution processors that say the orchestrator turns every failure
into a result are rewritten.

**4. The six tasks** lose their `try { … } catch (Exception e) { log.error…; throw new TaskExecutionException(…, e); }`
blocks. The body stays; an exception leaves the task as itself and the orchestrator logs it once.
- `PersistOrderTask` keeps a catch for `DataIntegrityViolationException`, narrowed: it refuses as
  a duplicate only when the violation names `uq_orders_session_cl_ord_id`; otherwise it rethrows.
- `ProjectTask` no longer wraps a projection's exception with the projection's name; the stack
  trace names the projection class when the projection itself throws (see the note on D5 for the
  case where it does not).
- `UpdateOrderTask` keeps its own `TaskExecutionException` for missing context values.
- The `throws TaskExecutionException` clauses stay where the body still throws one, and stay on
  `Task.execute`.

**5. `ConstraintViolations`** (new, `oms/service/ConstraintViolations.java`): the private
`violates(DataIntegrityViolationException, String)` of `OrderEventAppender` moves here as
`public static boolean names(DataIntegrityViolationException e, String constraint)`, so the
appender and `PersistOrderTask` decide the same way. No behaviour change in the appender.

**6. `TaskOrchestrator`** is unchanged in behaviour: it still returns a result for every task and
is the one place a thrown exception is logged at ERROR. Its class Javadoc gains two sentences on
refusal and fault.

**7. Not changed:** `CommandDispatcher`, `CommandListener`, `CommandController`,
`GlobalExceptionHandler`, `KafkaConsumerConfig`, `CommandBackOffs`, oms-kafka-errors. They already
do the right thing with an exception; only their Javadoc is touched where it describes the old
behaviour.

**What each entry point then does with a fault**

| Cause in the chain | Kafka | REST | Command log |
|---|---|---|---|
| `ConcurrencyFailureException` | retried without limit (`CommandBackOffs`) | `409`, `retryable: true` | `FAILED` per attempt |
| `NullPointerException`, `ClassCastException`, `IllegalArgumentException`, index errors, `UnsupportedOperationException`, serialization errors | dead-lettered at once | `500` | `FAILED` |
| anything else (`QueryTimeoutException`, an unavailable database, an integrity violation, `IllegalStateException`, a bare `TaskExecutionException`) | retried for `kafka.error-policy.retry-for`, then dead-lettered | `500` | `FAILED` per attempt |

**Proposal bullets → where**

| What Changes bullet | Where |
|---|---|
| Refusal and fault told apart | `PipelineResults.rethrowFault` |
| Kafka fault follows the error policy; counted `failed` | exception leaves `CommandListener.handle` (existing code) |
| REST fault answers `500` | `GlobalExceptionHandler.handleGeneric` matches `PipelineFaultException` itself, so a `4xx` handler for its cause is not consulted |
| Command log `FAILED` | `CommandDispatcher.dispatchBound` catch (existing code) |
| Create rethrows a concurrency failure | `OrderCreateCommandProcessor` calls the shared helper |
| Other integrity violation on create is a fault | `PersistOrderTask` narrowed catch |
| One ERROR event per failure | task catch blocks and the processor's ERROR loop removed |

## Contract Changes

None — no OpenAPI path or schema and no Avro schema changes. The `500` problem detail
(`urn:oms:error:internal`) is what the command API already answers for a failure outside a task.

## Data & Persistence

None — no table, column, index or changelog. `command_log` receives `FAILED` rows where it
received `REFUSED` rows; it already holds one row per attempt (its `command_id` is not unique).

## Events & Messaging

None new. No event type, outbox message, topic or schema changes.

- A fault rolls the command back, so it appends no `order_events` row and stages no outbox row
  (P-05, P-06 unchanged).
- More records can reach `<command topic>.oms-core.DLT`. A record that is retried holds its
  partition for up to `kafka.error-policy.retry-for` (2 minutes by default, 3 s in the tests), as
  any listener failure does today.
- Redelivery after a fault is safe: the failed attempt committed nothing, and the retry passes the
  same dedup lookups (`(order_id, execid)`, `(order_id, command_id)`).

## Domain, State & Orchestration

- No state transition, validation rule or pipeline sequence changes
  (`CommandPipelineSequenceTest` stays as it is).
- The contract of a task becomes explicit: return `TaskResult.failed(name, message)` to refuse a
  command; throw for anything else. `DuplicateCommandException` is the one exception that refuses.
- Error responses: a fault is `500` `urn:oms:error:internal` with the generic detail "An unexpected
  error occurred"; the cause is in the log and in the `FAILED` command-log row's reason. Refusals
  keep their status, problem type and text.

## Alternatives & Decisions

- **D1 — The processors decide, through one helper; the orchestrator keeps returning results.**
  Alternative: let `TaskOrchestrator.execute` throw on a task exception. Rejected: the orchestrator
  is in `org.example.common.orchestration` and must not know `DuplicateCommandException` or
  Spring's `ConcurrencyFailureException`; it also still has to close its observations and record
  the failed task on them, which it does today on the result. One helper called by five processors
  is the smaller change and follows `rethrowConcurrencyFailure`.
  *Changed after the independent review:* the orchestrator returns a result for a **task's**
  failure only. An exception from its own bookkeeping (an observation handler, a task's name) has
  no failed task result to carry it, so `rollBackAndRethrowFault` would have returned and the
  processor would have answered a refusal. `TaskOrchestrator.execute` now logs and rethrows it
  (`TaskOrchestratorObservationTest#failureOutsideATaskIsThrownNotReturned`). It needs no
  knowledge of the two exception types.
- **D2 — A fault is thrown as `PipelineFaultException` with the original as its cause, not as the
  original exception.** Alternatives: rethrow the root cause, or rethrow the task's exception.
  Rejected: a task's exception can be the checked `TaskExecutionException`; and
  `GlobalExceptionHandler` answers `400` for an `IllegalArgumentException` and `409` for a
  `DataIntegrityViolationException` or `StateTransitionException`, which would report a server
  fault as the caller's. Spring resolves a handler for the thrown type before it looks at the
  cause, so the wrapper reaches the `500` handler. `ErrorClassifier` and `CommandBackOffs` walk the
  cause chain, so Kafka classification is the same as for the original.
- **D3 — A concurrency failure is still thrown as itself.** It keeps `409` with `retryable: true`
  and the unbounded Kafka back-off, and `rethrowConcurrencyFailure` runs before `rethrowFault`.
- **D4 — Invariant violations are not given a type that is dead-lettered at once.** They stay
  `TaskExecutionException` or `IllegalStateException`, which the table retries for the window
  before the dead letter. Alternative: throw them as a type the table calls not retryable.
  Rejected for this ticket: `IllegalStateException` is retryable on purpose (transaction and JDBC
  failures use it), holding the partition keeps the key's commands in order for those two minutes,
  and no such violation has been observed. It can be revisited with SPEC-0149.
- **D5 — The catch-and-wrap blocks are removed from all six tasks, `ProjectTask` included.**
  Alternative: keep `ProjectTask`'s wrap, which names the projection. Rejected: the goal says to
  drop them, the stack trace names the projection class, and one rule for every task is simpler.
  *Noted during implementation:* the stack trace names the projection only when `project`
  throws. A failure while `ProjectTask` stages a projection's messages
  (`OrderEventAppender.stageMessage`) shows `ProjectTask` and the appender, not the projection.
  With one projection (`OrderExecutionProjection`) nothing is lost today; when a second one is
  added, `ProjectTask` should name the projection it was staging for.
- **D6 — `ConstraintViolations` is extracted, not copied.** `PersistOrderTask` needs the same
  constraint-name test the appender has. Copying it would give two places to keep right.
- **D7 — A duplicate caught by the unique constraint is still logged at ERROR by the
  orchestrator.** The orchestrator cannot know it is a refusal (D1). It needs two deliveries racing
  past a lookup made under the order's row lock, so it is rare. AC-9 covers refusals without an
  exception.
  *Added after the independent review:* the orchestrator's ERROR line carries the context's ids
  (`oms.order_id`, `oms.correlation_id`), because the task lines that were removed carried the
  order id and the one line that is left has to say which order failed
  (`TaskOrchestratorObservationTest#taskFailureIsLoggedOnceWithTheContextIds`).
- **D8 — The entry points' own failure lines stay.** `GlobalExceptionHandler.handleGeneric` logs
  "Unexpected error" and the Kafka error handler logs a dead letter. They also report failures from
  outside a pipeline. AC-9 is about the task, the orchestrator and the processor.
- No new dependency and no build change (P-17).

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| A refusal that some path signals with an exception turns into a `500` or a dead letter | The throw-site table above; AC-7 runs the existing refusal tests unchanged (REST, Kafka, command log) and a new test per processor |
| A deterministic fault holds a partition for the retry window, then is dead-lettered while later commands of the key run | Accepted (D4). The dead-letter alert fires; ordering after a dead letter is SPEC-0149 |
| A database outage longer than the window dead-letters commands | Accepted in the proposal: a dead letter keeps the record for a redrive, an acknowledged refusal does not |
| A processor unit test fails on `NoTransactionException` | The helper's rollback is guarded by `isActualTransactionActive()`, so processors run outside a transaction in unit tests |
| Removing a task's catch changes which exception a test expects | `PublishOrderEventTaskTest` and `ProjectTaskTest` are rewritten in the same task as the code; `./gradlew test` covers the rest |
| Peer session SPEC-0133 edits oms-core tests and Gradle inputs at the same time | No shared file is expected (`KnownMeters`, dashboards); verify runs in a quiet window as usual |

## Test Strategy

New test support: `oms-core/src/test/java/org/example/oms/testsupport/MockedProcessors.java` holds
the `withMockedDependencies` builder now private to `CommandPipelineSequenceTest` (that test then
uses it), with an option for a real `TaskOrchestrator` and access to each mocked dependency by
type. Integration tests use the spied world (`AbstractSpiedWorldIntegrationTest`): its
`OrderExecutionProjection` spy runs inside `ProjectTask`, so stubbing `project(…)` is a fault
inside a real task of the fill pipeline, with no new Spring context.

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit | `CommandListenerTest#taskFaultLeavesTheListenerAndCountsFailed` (new) | a real `ExecutionCommandProcessor` and dispatcher (`MockedProcessors`), with `PersistExecutionTask` throwing `QueryTimeoutException`; `handle` of an `ExecutionCreateCmd` throws `PipelineFaultException` with that cause; `oms.commands.consumed{type=ExecutionCreateCmd,outcome=failed}` is 1 and `outcome=refused` is 0; `commandLogWriter.failed` is called and `refused` is not |
| AC-2 | unit | `ProcessorFaultTest#taskFaultIsThrown` (new, `org.example.oms.service`), parameterised over the five processors | each processor, built by `MockedProcessors` with a real orchestrator, with one task throwing `QueryTimeoutException`: `process` throws `PipelineFaultException` whose cause is that exception |
| AC-2 | unit | `PipelineResultsTest#faultIsThrownWithItsTaskAndCause`, `#faultWrappedByATaskIsThrown` (new); `#otherFailuresAreLeftToTheCaller` is replaced | `rollBackAndRethrowFault` throws for a raw exception and for one wrapped in `TaskExecutionException`, naming pipeline and task |
| AC-3 | unit | `ProcessorFaultTest#createRethrowsAConcurrencyFailure` (new) | a `CannotAcquireLockException` from a create task leaves `OrderCreateCommandProcessor.process` as itself |
| AC-3 | web-mvc | `CommandControllerWebMvcTest#orderCreate_lockFailure_returns409Retryable` (new) | `409` and `$.retryable == true` |
| AC-4 | integration | `CommandErrorPolicyIntegrationTest#faultInsideATaskIsRetriedAndAppliedOnce` (new) | `projection.project` throws `QueryTimeoutException` once for the fill, then runs; after the redelivery: one execution row, event versions `[1, 2, 3]`, command-log outcomes of the fill `[FAILED, APPLIED]`, one record for the order on `oms_executions` and on `oms_order_executions` and three on `oms_orders` (`TestConsumers.count`), nothing on the DLT |
| AC-5 | integration | `CommandErrorPolicyIntegrationTest#programmingErrorInsideATaskIsDeadLetteredAtOnce` (new) | `projection.project` throws `NullPointerException` for fill A; fill B follows on the same key: one dead letter (A, original bytes), `project` called once for A, B applied (one execution row, versions `[1, 2, 3]`), command-log outcomes of A `[FAILED]` with no `REFUSED` |
| AC-6 | web-mvc | `CommandControllerWebMvcTest#taskFault_returns500EvenWhenItsCauseMapsTo4xx` (new) | a processor throwing `PipelineFaultException` around an `IllegalArgumentException` answers `500` with `$.type == urn:oms:error:internal` |
| AC-6 | integration | `ProjectionIntegrationTest#failingProjection_rollsBackTheFill` (extended) | the REST fill answers exactly `500`; no execution, event or projection row; the command log holds a `FAILED` row for it |
| AC-7 | unit | `ProcessorFaultTest#refusalIsReturnedNotThrown`, `#duplicateFromTheConstraintIsARefusal` (new), parameterised over the five processors | a task returning `TaskResult.failed(name, "reason")` gives an unsuccessful result with that reason; a task failing with a wrapped `DuplicateCommandException` gives an unsuccessful result with `duplicate` true |
| AC-7 | unit, web-mvc, integration | existing, unchanged: `CommandListenerTest#rejectedOrderCreate_isAcknowledgedNotThrown`, `#countsAppliedRefusedFailed`; `CommandControllerWebMvcTest#lifecycleCommand_failure_returns400Failed`, `#lifecycleCommand_duplicate_returns409DuplicateCommand`; `ValidateExecutionTaskTest`; `PersistOrderTaskTest#execute_whenDuplicateSessionAndClOrdId_returnsFailure`; `ProjectionIntegrationTest#refusedFills_writeNoViewRow`; `ExpectedVersionIntegrationTest#staleVersionIsRefusedOverRest`, `#staleVersionIsRefusedOverKafka`; `CommandLogIntegrationTest#refusedRestCommandIsLoggedAndSurvivesRollback`; `CommandLogKafkaIntegrationTest#refusedKafkaCommandIsAcknowledgedAndLogged`, `#duplicateFillCommandIdOnKafkaIsAcknowledged`; `DuplicateCommandIntegrationTest#duplicateFillCommandIdOverRestIs409` | fills on a non-LIVE order, overfills, repeated `execId`, stale `expectedVersion`, repeated `(sessionId, clOrdId)` and duplicate commands are refused with the same text, status, acknowledgement and `REFUSED` row |
| AC-8 | unit | `PersistOrderTaskTest#otherIntegrityViolation_isThrown`, `#uniqueSessionClOrdIdViolation_isRefusedAsDuplicate` (new) | a violation naming another constraint leaves the task as itself; one naming `uq_orders_session_cl_ord_id` is the "Duplicate order" refusal |
| AC-8 | unit | `ProcessorFaultTest#createWithAnotherIntegrityViolationIsAFault` (new) | the create processor with a real `PersistOrderTask` throws `PipelineFaultException` around the violation |
| AC-9 | unit | `ProcessorFaultTest#oneErrorEventPerFault`, `#refusalWritesNoErrorEvent` (new), parameterised over the five processors, with a Logback `ListAppender` on logger `org.example` | fault: exactly one ERROR event, logger `TaskOrchestrator`, throwable attached; refusal: no ERROR event |
| AC-9 | unit | `TaskFaultPropagationTest` (new, `org.example.oms.service`), one method per task of the six | the real task, with a dependency throwing `QueryTimeoutException`, throws that same instance and logs no ERROR event; `PublishOrderEventTaskTest#execute_wrapsAppenderFailureSoThePipelineRollsBack` and the two failure tests of `ProjectTaskTest` are rewritten to this behaviour |

Commands: `cd oms-core && ./gradlew test --tests '<class>'` for the unit and web-mvc tests,
`./gradlew integrationTest --tests '<class>'` for the integration tests, `./gradlew check` at the end.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | no contract is added or changed |
| P-02 | Specification before code, generated models only | n/a | no API or message change; no model is written by hand |
| P-03 | Never edit generated code | comply | nothing under `build/generated*` is touched |
| P-04 | Contracts evolve compatibly | n/a | no contract change |
| P-05 | Every state change is recorded in the event log | comply | no new state change; a fault rolls back the order, its event and its outbox rows together, AC-4 and AC-5 assert the event versions |
| P-06 | Kafka only through the transactional outbox | comply | no publishing code is touched; `KafkaOutboxArchitectureTest` stays green |
| P-07 | Schema changes through new Liquibase changesets | n/a | no schema change |
| P-08 | Concurrency and idempotency are explicit | comply | concurrency failures keep their own path, now from the create processor too (AC-3); a retried fault is applied once (AC-4); duplicate refusals unchanged (AC-7) |
| P-09 | Commands and queries stay separate | comply | only the command path changes; `CommandQuerySeparationArchitectureTest` stays green |
| P-10 | State transitions go through the state machine and task pipeline | comply | no transition or task sequence changes; `CommandPipelineSequenceTest` and `StateTransitionArchitectureTest` stay green |
| P-11 | Layering and conventions | comply | the helper sits in `PipelineResults` beside its sibling; new classes in `org.example.oms.service`; `LayeringArchitectureTest` stays green |
| P-12 | Jackson 3 only | n/a | no JSON code is touched |
| P-13 | Errors and validation follow the framework specs | comply | a fault answers the existing RFC 7807 `500` problem; this ticket removes the place where exceptions were swallowed into refusals; `exception-handling.md` is updated |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | each AC has at least one test in the table above, written before the code it tests |
| P-15 | Observability | comply | one ERROR line with the stack trace per fault; `oms.commands.consumed{outcome=failed}`, `oms.task{outcome,error}` and the dead-letter counter now count faults that were hidden; no new meter |
| P-16 | Security | comply | no secret or input handling changes; the `500` body keeps its generic detail, the cause stays in the log |
| P-17 | Simplicity and dependencies | comply | one exception class, one helper, one small utility; code is removed from six tasks and five processors; no dependency or build change |
| P-18 | Modules build standalone | comply | oms-core only; `./gradlew check` in oms-core; oms-kafka-errors and oms-contracts untouched |
| P-19 | Documentation follows behaviour | comply | the pages under Knowledge Base Updates change in this ticket |

## Knowledge Base Updates

- `oms-knowledge-base/framework/task-orchestrator.md` — Error Handling: a task refuses with
  `TaskResult.failed(name, message)` and throws for anything else; the example that catches and
  wraps is replaced; how a processor calls `PipelineResults.rollBackAndRethrowFault`.
- `oms-knowledge-base/framework/exception-handling.md` — the Kafka outcome table gets a row for a
  fault inside a task, and the implementation-status note says a task fault answers `500`.
- `oms-knowledge-base/architecture/patterns/kafka-messaging.md` — rule 4: a refusal is a result
  without an exception; a fault inside a task follows rule 5.
- `oms-knowledge-base/architecture/patterns/transaction-handling.md` — the outcome table gets the
  fault row (`FAILED`, rolled back, rethrown) and line 35 says what a failing task does.
- `oms-knowledge-base/architecture/patterns/logging-and-tracing.md` — one ERROR line per failed
  task, from the orchestrator, if the page describes the task lines.
- `oms-knowledge-base/architecture/assessments/architecture-review-2026-12-16.md` is point in time
  and is not edited; `oms-knowledge-base/log.md` gets the entry that R-1 and R-18 are closed.
