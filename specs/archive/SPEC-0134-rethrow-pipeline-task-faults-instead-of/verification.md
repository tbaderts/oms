# Verification — SPEC-0134: Rethrow pipeline task faults instead of refusing commands

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Every test below ran in the `spec verify` run of 2026-12-17 07:43 UTC, the second run, made after the review fixes (`evidence/oms-core-1.log`,
`./gradlew check`). Its JUnit report is in `oms-core/build/test-results/test` (unit, web-mvc) or
`oms-core/build/test-results/integrationTest`, with no failure, error or skip in any class named
here.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | A task throwing `QueryTimeoutException` leaves `CommandListener.handle`; counted `failed`, not `refused` | `CommandListenerTest#taskFaultLeavesTheListenerAndCountsFailed`: a real `ExecutionCommandProcessor` and dispatcher, `PersistExecutionTask` throws `QueryTimeoutException`; `handle` throws `PipelineFaultException` with that cause; `oms.commands.consumed{type=ExecutionCreateCmd}` is 1 for `failed` and 0 for `refused`; `CommandLogWriter.failed` called, `refused` never | PASS |
| AC-2 | Each of the five processors throws on a task fault | `ProcessorFaultTest#taskFaultIsThrown` (parameterised over the five processors): `process` throws `PipelineFaultException` naming the task, with the task's exception as cause. `PipelineResultsTest#faultIsThrownWithItsTaskAndCause`, `#faultWrappedByATaskIsThrown`. A failure of the orchestrator outside a task is thrown, not returned: `TaskOrchestratorObservationTest#failureOutsideATaskIsThrownNotReturned` | PASS |
| AC-3 | A create rethrows a concurrency failure; REST answers 409, retryable | `ProcessorFaultTest#createRethrowsAConcurrencyFailure` (the `CannotAcquireLockException` leaves the processor as itself); `PipelineResultsTest#concurrencyFailureIsThrownAsItselfNotAsAFault`; `CommandControllerWebMvcTest#orderCreate_lockFailure_returns409Retryable` (`409`, `$.retryable == true`) | PASS |
| AC-4 | Kafka: a fill failing once on a transient database exception is applied exactly once after redelivery | `CommandErrorPolicyIntegrationTest#faultInsideATaskIsRetriedAndAppliedOnce`: the projection inside `ProjectTask` throws `QueryTimeoutException` once; then one execution row, event versions `[1, 2, 3]` with the fill at 3, command-log outcomes of the fill `[FAILED, APPLIED]`, one record for the key on `oms_executions` and on `oms_order_executions`, three on the order topic (create, accept, fill), no dead letter | PASS |
| AC-5 | Kafka: a `NullPointerException` in a task is dead-lettered without a retry; nothing persisted; `FAILED`, no `REFUSED`; the partition moves on | `CommandErrorPolicyIntegrationTest#programmingErrorInsideATaskIsDeadLetteredAtOnce`: one dead letter with the original bytes, the task called once, done in less than the retry window; no execution row for the failed fill; event versions `[1, 2, 3]` with the second fill at 3; one record on `oms_executions` (the second fill); fill outcomes `[FAILED, APPLIED]`; dead-letter counter for `NullPointerException` +1 | PASS |
| AC-6 | REST: a task fault answers 500 `urn:oms:error:internal`; only the `FAILED` row is kept | `CommandControllerWebMvcTest#taskFault_returns500EvenWhenItsCauseMapsTo4xx` (`500`, `$.type == urn:oms:error:internal`, although the cause is an `IllegalArgumentException`); `ProjectionIntegrationTest#failingProjection_rollsBackTheFill` (status `500`; one `FAILED` command-log row for the fill; order state, `cumQty` and `txNr` unchanged; no execution, event or projection row; the next fill gets version 3) | PASS |
| AC-7 | Refusals behave as before | New: `ProcessorFaultTest#refusalIsReturnedNotThrown`, `#duplicateFromTheConstraintIsARefusal` (five processors), `PipelineResultsTest#refusalsAreLeftToTheCaller`. Existing, unchanged and green: `CommandListenerTest#rejectedOrderCreate_isAcknowledgedNotThrown`, `#countsAppliedRefusedFailed`; `CommandControllerWebMvcTest#lifecycleCommand_failure_returns400Failed`, `#lifecycleCommand_duplicate_returns409DuplicateCommand`; `ValidateExecutionTaskTest`; `PersistOrderTaskTest#execute_whenDuplicateSessionAndClOrdId_returnsFailure`; `EventSourcingIntegrationTest#duplicateExecution_isRejectedAndChangesNothing`, `#failedPipeline_leavesNoPartialWrites` (overfill), `#fillWithRepeatedCommandId_isRefusedAsDuplicate` (the processor returns an unsuccessful result on PostgreSQL); `ExpectedVersionIntegrationTest`; `CommandLogIntegrationTest`; `CommandLogKafkaIntegrationTest`; `DuplicateCommandIntegrationTest`. No existing refusal test was edited: `git diff --numstat` shows `CommandListenerTest`, `CommandControllerWebMvcTest`, `PersistOrderTaskTest` and `EventSourcingIntegrationTest` with added lines only (new methods), and `ValidateExecutionTaskTest`, `ExpectedVersionIntegrationTest`, `CommandLogIntegrationTest`, `CommandLogKafkaIntegrationTest` and `DuplicateCommandIntegrationTest` untouched | PASS |
| AC-8 | A create insert that violates another constraint is a fault, not "Duplicate order" | `PersistOrderTaskTest#otherIntegrityViolation_isThrown`, `#uniqueSessionClOrdIdViolation_isRefusedAsDuplicate`; `ProcessorFaultTest#createWithAnotherIntegrityViolationIsAFault` (real `PersistOrderTask`; the processor throws `PipelineFaultException` around the violation). On PostgreSQL: `EventSourcingIntegrationTest#duplicateSessionAndClOrdId_isRecognisedByItsConstraintName` (the duplicate insert is named by `uq_orders_session_cl_ord_id`, an over-long `clOrdId` is not) | PASS |
| AC-9 | Exactly one ERROR event per fault, from `TaskOrchestrator`; none for a refusal | `ProcessorFaultTest#oneErrorEventPerFault`, `#refusalWritesNoErrorEvent` (five processors, Logback `ListAppender` on logger `org.example`): one ERROR event, logger `TaskOrchestrator`, throwable attached; none for a refusal. `TaskFaultPropagationTest` (six tasks): the exception leaves the task as the same instance and the task logs no ERROR event. `TaskOrchestratorObservationTest#taskFailureIsLoggedOnceWithTheContextIds`: that one line names the task, `oms.order_id` and `oms.correlation_id` | PASS |

## Goal Assessment

The goal has six parts; each is met.

- **A task result carrying an exception other than a duplicate command is a fault, and every
  processor rethrows it, the create processor included.** All five processors call
  `PipelineResults.rollBackAndRethrowFault` first on a result that did not succeed (AC-2). The
  create processor, which did not even rethrow concurrency failures before, now does (AC-3).
- **Kafka retries or dead-letters; REST answers 500, not 400.** Shown end to end against Kafka and
  PostgreSQL (AC-4, AC-5) and over REST (AC-6). The wrapper answers 500 even when its cause is an
  exception the REST advice would map to 4xx.
- **A refusal stays a result with a message.** No existing refusal test changed, and all pass (AC-7).
- **A listener test with a task throwing `QueryTimeoutException`.** AC-1, with a real processor and
  dispatcher, so it exercises the whole path from the task to the listener.
- **Log the failure once, in the orchestrator; drop the catch-and-wrap blocks.** The blocks are
  gone from all six tasks and from `ExecutionCommandProcessor`'s `Task failed` loop (AC-9).
- **Closes R-1 and R-18.** Recorded in `oms-knowledge-base/log.md` (2026-12-17).

One consequence the design did not foresee, found by the independent review and not fixed here:

- **A command that is valid by its contract can now end as a fault, through the database.** The
  contracts put no maximum length on `sessionId`, `clOrdId`, `text`, `execId` or `lastMkt`; the
  columns are `VARCHAR(255)`. An over-long value used to be refused with a wrong reason. It is now
  a fault, as AC-8 asks: REST answers `500` where `400` is right, and a Kafka record is retried
  for the retry window (two minutes) and holds its partition before it is dead-lettered. This was
  reasoned from the code, not reproduced. The goal is met all the same: the record is no longer
  acknowledged as refused, and it ends on the dead-letter topic. The fix is length validation at
  the boundary, a contract change: SPEC-0150.

Left out on purpose, and named so it is not mistaken for done:

- **Over REST a fault is logged at ERROR twice**: once by the orchestrator and once by
  `GlobalExceptionHandler`, which reports every unexpected failure (design D8). "Once" holds inside
  the pipeline, which is what AC-9 measures.

- **A duplicate caught by the unique constraint is still logged at ERROR** by the orchestrator
  (design D7). It is a refusal, and is treated as one; only the log level is wrong, and it needs a
  race past a lookup made under the order's row lock.
- **A fault that is retryable holds its partition for the retry window** (two minutes) before the
  dead letter. That is the error policy as designed; SPEC-0149 is about what follows a dead letter.
- **Invariant violations have no dead-letter-at-once type** (design D4): an `IllegalStateException`
  from a task is retried for the window first.
- **`ProjectTask` no longer names the projection** when staging its messages fails (design D5,
  noted during implementation). With one projection nothing is lost.

## Policy Review

Answered against the working-tree diff of this ticket's files (the tree also holds SPEC-0133's
uncommitted changes, which the `R09` and `R10` warnings of the policy check are about).

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract touched |
| P-02 | Specification before code, generated models only | N/A | No API or schema change; the REST status for a fault was already `500` in the error spec |
| P-03 | Never edit generated code | PASS | Nothing under `build/generated` changed |
| P-04 | Contracts evolve compatibly | N/A | No contract touched |
| P-05 | Every state change is recorded in the event log | PASS | `OrderEventAppender` changed only in `violates`, which now delegates to `ConstraintViolations.names` with the same logic. A fault rolls the whole command back, so no state changes without its event (AC-5, AC-6 assert the event versions) |
| P-06 | Kafka only through the transactional outbox | PASS | No publishing code added; `KafkaOutboxArchitectureTest` passed in the run |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change |
| P-08 | Concurrency and idempotency are explicit | PASS | A concurrency failure is still thrown as itself, now from the create processor too (AC-3). Redelivery after a fault applies the fill once (AC-4). Duplicate tests unchanged and green (AC-7) |
| P-09 | Commands and queries stay separate | PASS | Command path only; `CommandQuerySeparationArchitectureTest` passed |
| P-10 | State transitions go through the state machine and task pipeline | PASS | No transition added or bypassed; `StateTransitionArchitectureTest` passed with its exception list unchanged |
| P-11 | Layering and conventions | PASS | The two new classes sit beside `PipelineResults` in `org.example.oms.service`; `LayeringArchitectureTest` passed |
| P-12 | Jackson 3 only | N/A | No JSON code touched |
| P-13 | Errors and validation follow the framework specs | PASS | A fault answers the existing `500` Problem+JSON `urn:oms:error:internal`. Exceptions are no longer caught and returned as refusals; the one catch that remains (`PersistOrderTask`) turns one named constraint into a refusal and rethrows everything else |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Tasks T-2 to T-6 each began with tests that failed for the expected reason before the code was written; every AC has a test in the table above, and every production change has test changes in oms-core |
| P-15 | Observability | PASS | One ERROR line per fault from the orchestrator, with the task, `oms.order_id`, `oms.correlation_id` and the stack trace; refusals at WARN with `orderId`. The `oms.commands.consumed` outcome is now `failed` for a fault (AC-1). Task and pipeline spans unchanged |
| P-16 | Security | PASS | No secret, input boundary or entitlement touched. The `500` body carries "An unexpected error occurred", not the exception message |
| P-17 | Simplicity and dependencies | PASS | No dependency or build change by this ticket. One helper call per processor and two small classes (53 lines); main code grows by 33 lines net |
| P-18 | Modules build standalone | PASS | `./gradlew check` in oms-core exit 0 (`evidence/oms-core-1.log`) |
| P-19 | Documentation follows behaviour | PASS | `framework/task-orchestrator.md` (Error Handling), `framework/exception-handling.md`, `architecture/patterns/kafka-messaging.md`, `transaction-handling.md`, `logging-and-tracing.md` and `log.md` updated; okf-check, check-kb-refs and docs-check exit 0 |

## Independent Review

The `spec-reviewer` agent reviewed the diff with fresh context. Its verdict: **MET**, every AC
proven, no blocking finding, one major and six minor findings. It re-ran no test.

| # | Severity | Finding | Resolution |
|---|---|---|---|
| 1 | major | Strings without a maximum length in the contract (`sessionId`, `clOrdId`, `text`, `execId`, `lastMkt`) reach `VARCHAR(255)` columns. Such a command is now a fault: REST `500`, and on Kafka a two-minute partition hold before the dead letter. The design said no throw site is reachable by a well-formed command | **Confirmed, not fixed here.** The contract has no `maxLength` on those fields (`oms-cmd-api.yml`), and `ErrorClassifier` treats the violation as retryable. The behaviour is what AC-8 asks for, and the reviewer rates it not blocking. The fix is validation at the boundary, which changes the contract and needs the limits decided: filed as SPEC-0150. The design's statement is corrected in design.md |
| 2 | minor | An exception outside the orchestrator's per-task catch (an observation handler, a task's name) came back as a failed pipeline with no failed task, which a processor answers as a refusal | **Fixed.** `TaskOrchestrator.execute` logs and rethrows it. `TaskOrchestratorObservationTest#failureOutsideATaskIsThrownNotReturned`, seen failing first |
| 3 | minor | The one ERROR line lost the order id the removed task lines carried; over REST the fault is logged a second time by `GlobalExceptionHandler` | **Fixed** for the ids: the line is now `Task <name> failed {oms.correlation_id=…, oms.order_id=…}` (`TaskOrchestratorObservationTest#taskFailureIsLoggedOnceWithTheContextIds`, seen failing first). **Not changed** for the second line: design D8 keeps the entry points' own failure lines; named in the Goal Assessment |
| 4 | minor | `ProjectionIntegrationTest#refusedFills_writeNoViewRow`, cited for AC-7, asserts only "not 201" and would pass on a 500 | **Evidence corrected.** AC-7 now cites the `EventSourcingIntegrationTest` methods that assert an unsuccessful result for a repeated `execId`, an overfill and a repeated `commandId`; those methods are unchanged and green |
| 5 | minor | The narrowed duplicate catch was tested only with a hand-built Hibernate exception | **Fixed.** `EventSourcingIntegrationTest#duplicateSessionAndClOrdId_isRecognisedByItsConstraintName` drives the insert on PostgreSQL. A test with two racing creates is left as a follow-up |
| 6 | minor | Knowledge base: an example that does not compile, Pattern 4 logging task failures in the caller, "a refusal writes no ERROR line" not true for a constraint-caught duplicate, "the listener logs the failed command" | **Fixed**, all four, in `framework/task-orchestrator.md` and `architecture/patterns/logging-and-tracing.md` |
| 7 | minor | The `FAILED` reason repeated the cause's message; unused `@Slf4j` in `ProjectTask`; class Javadoc of two processors named only conflicts as rethrown | **Fixed.** `CommandDispatcherTest#pipelineFaultIsLoggedAsFailedWithItsCauseOnce` (seen failing first); the annotation removed; both Javadocs updated |

The automated evidence below is from the run after these fixes.

## Automated Evidence

`evidence/last-run.json`, run at 2026-12-17 07:43 UTC (the run after the review fixes; a first run at 07:11 UTC also passed), result `pass`, modules oms-core and
oms-knowledge-base.

| Module | Command | Exit | Log |
|---|---|---|---|
| — | policy check (changes since main) | PASS, 0 errors, 4 warnings | `last-run.json` |
| oms-core | `./gradlew check` (759 s) | 0 | `evidence/oms-core-1.log` |
| oms-knowledge-base | `node ../tools/okf-check/okf-check.mjs .` | 0 | `evidence/oms-knowledge-base-1.log` |
| oms-knowledge-base | `npm --prefix ../tools/okf-check test` | 0 | `evidence/oms-knowledge-base-2.log` |
| oms-knowledge-base | `node ../tools/okf-check/check-kb-refs.mjs ..` | 0 | `evidence/oms-knowledge-base-3.log` |
| oms-knowledge-base | `node ../tools/docs-check/docs-check.mjs --root ..` | 0 | `evidence/oms-knowledge-base-4.log` |
| oms-knowledge-base | `npm --prefix ../tools/docs-check test` | 0 | `evidence/oms-knowledge-base-5.log` |

- oms-core test reports of that run: 1,222 unit and web-mvc tests in 155 classes (4 skipped: the
  load and profile runner tests, none of them named above), 514 integration tests in 108 classes; no failure or error.
- The four policy warnings are about `docker-compose.yml` and `oms-core/build.gradle`, which
  SPEC-0133 changed and this ticket did not.

## Follow-ups

- **SPEC-0150** (filed): refuse over-long command strings at the boundary, and decide whether the
  error policy dead-letters a database data exception at once (review finding 1).
- An integration test with two racing creates of the same `(sessionId, clOrdId)`, to drive the
  constraint path of `PersistOrderTask` end to end (review finding 5).
- Log a duplicate that the unique constraint caught at WARN, not ERROR (design D7). Small; fits
  SPEC-0141 (one fact line per command).
- Give invariant violations an exception type the error policy dead-letters at once (design D4),
  with SPEC-0149.
- When a second projection is added, name the projection in `ProjectTask`'s staging failure
  (design D5).

## Verdict

Verdict: GOAL MET
