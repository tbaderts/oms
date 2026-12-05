# Verification — SPEC-0108: Declare pipeline task order in one place

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Test reports: `oms-core/build/test-results/test` and `…/integrationTest`, from the `./gradlew check`
run in `evidence/oms-core-1.log`.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Each of the five pipelines runs exactly its declared, pinned sequence | `CommandPipelineSequenceTest#orderCreationPipelineRunsItsDeclaredSequence`, `#orderPlacementPipelineRunsItsDeclaredSequence`, `#orderLifecyclePipelineRunsItsDeclaredSequence`, `#executionProcessingPipelineRunsItsDeclaredSequence`, `#executionLifecyclePipelineRunsItsDeclaredSequence` (5/5). Each runs the real processor's `pipeline()` through a real `TaskOrchestrator` with a recording observation handler. It asserts the `pipeline <name>` contextual name and the ordered `task <name>` children. The reviewer checked each pinned list against the old `getOrder()` values at HEAD: they equal the old sorted order | PASS |
| AC-2 | Reversing a declaration reverses the run order; no task value overrides it | `TaskPipelineTest#declarationOrderAloneDecidesExecutionOrder`: `of("P",a,b)` runs A,B and `of("P",b,a)` runs B,A, read from an execution log. `PipelineDeclarationGuardTest#taskDeclaresNoGetOrder` shows that no override is possible | PASS |
| AC-3 | Empty, `null` or duplicate declaration → `IllegalArgumentException` naming pipeline and task; nothing runs | `TaskPipelineTest#rejectsEmptyDeclaration`, `#rejectsNullTask` (names the 1-based position: a `null` has no name), `#rejectsSameTaskTwice` (task name and both positions), `#orchestratorRefusesMalformedPipelineBeforeRunningAnything` (no task ran, no observation recorded), `#ofBuildsAValidDeclarationThatStopsOnFailure`; `TaskOrchestratorTest#rejectsEmptyPipeline` | PASS |
| AC-4 | No `getOrder` on `Task` or any implementation, no `sortByOrder`, one shared processor result type | `PipelineDeclarationGuardTest#taskDeclaresNoGetOrder`, `#noTaskImplementationDeclaresGetOrder` (classpath scan of every `Task` under `org.example`), `#taskPipelineHasNoSortByOrder`, `#processorsShareOneResultType` (all five `*CommandProcessor`s: no nested `*Result`, every public `process` returns `ProcessorResult`, the five old classes no longer load). Scope note under Independent Review, finding 2 | PASS |
| AC-5 | REST and Kafka flows unchanged (status, body, `order_events`, outbox) | `CommandControllerWebMvcTest` (23), `CommandListenerTest` (30), `CommandDispatcherTest` (23), `CommandRegistryTest`, `OrderLifecycleCommandProcessorTest` (59) and the full `integrationTest` suite (403 tests). `git diff -U0 -- oms-core/src/test` changes no `assert`, `verify(` or `andExpect` line in these tests, only result types and builder set-up. Assertions were added on `resultId` (review finding 1) | PASS |
| AC-6 | `oms_pipeline` / `oms_task` tag values unchanged | `TaskOrchestratorObservationTest` (5/5) passes and is unchanged (`git diff --quiet` exit 0). Pipeline names and task simple names are confirmed by `CommandPipelineSequenceTest` | PASS |

## Goal Assessment

Goal: declare the task order of each pipeline in one place, remove the per-task order numbers and
the copied processor result classes, so a pipeline can be read and reviewed as one sequence
(C-4, C-9).

- **One place.** Each of the five pipelines is one `TaskPipeline.of(name, t1, …, tn)` expression in
  its processor's public `pipeline()` method. The list order is the run order, and nothing else
  decides it.
  - `TaskPipeline` no longer sorts.
  - `Task#getOrder()` and all 27 overrides are gone.
  - A malformed declaration fails in `build()`/`of()` and again at `TaskOrchestrator#execute`.
- **Reviewable as one sequence.** `CommandPipelineSequenceTest` lists all five sequences side by
  side. The KB page `framework/task-orchestrator.md` shows the same table and explains how to insert
  a task.
- **Result classes.** `OrderCreateResult`, `OrderPlaceResult`, `OrderLifecycleResult`,
  `ExecutionProcessingResult` and `ExecutionLifecycleResult` are replaced by
  `org.example.oms.service.ProcessorResult`. Every SPEC-0106 registry handler now reads the same
  fields (`getOrderId`, `getResultId`, `getEventVersion`, `isDuplicate`, `isNotFound`,
  `getErrorMessage`, `getAction`).
- **Unchanged.** No sequence changed, and no contract, schema or message changed.

Left out on purpose, per the proposal: the ArchUnit form of the guards (SPEC-0109) and new tasks
(SPEC-0102/0103/0104). No material gap.

## Policy Review

Reviewed against `git diff $(git merge-base main HEAD)` plus the untracked files: `ProcessorResult`,
`CommandPipelineSequenceTest`, `PipelineDeclarationGuardTest` and `TaskPipelineTest`.

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract touched |
| P-02 | Specification before code, generated models only | PASS | `ProcessorResult` is an internal service type, not an API or message model |
| P-03 | Never edit generated code | PASS | Nothing under `build/generated` edited |
| P-04 | Contracts evolve compatibly | N/A | No OpenAPI or Avro change |
| P-05 | Every state change is recorded in the event log | PASS | Sequences unchanged (AC-1). The `order_events` and outbox assertions of the integration suite are unchanged and pass |
| P-06 | Kafka only through the transactional outbox | PASS | No new producer; publishing tasks keep their positions |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change |
| P-08 | Concurrency and idempotency are explicit | PASS | `DeduplicateCommandTask` and `CheckExpectedVersionTask` keep their positions, pinned by AC-1. `rethrowConcurrencyFailure` is untouched |
| P-09 | Commands and queries stay separate | N/A | Command side only |
| P-10 | State transitions go through the state machine and task pipeline | PASS | Same pipelines; the order is now explicit and validated |
| P-11 | Layering and conventions | PASS | Changes stay in `common.orchestration` and `oms.service.*`. `ProcessorResult` is Lombok `@Value @Builder`, next to `PipelineResults`. Inline FQNs of task fields became imports. Constructor injection is unchanged |
| P-12 | Jackson 3 only | N/A | No serialization code |
| P-13 | Errors and validation follow the framework specs | PASS | Refusal reasons are unchanged: the fill fallback moved into `PipelineResults.refusalReason(…, "Execution processing failed")`, which follows the same chain as the removed `firstFailure`. A malformed pipeline is a programming error thrown through the existing exception path |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Each AC has a test that was red before its change: `TaskPipelineTest` rejections, orchestrator refusal, guard tests, and `processorsShareOneResultType` red until T-8. All pass |
| P-15 | Observability | PASS | `oms.pipeline` and `oms.task` names and tags are unchanged (AC-6), and processor logs are unchanged |
| P-16 | Security | N/A | No input boundary, secret or entitlement |
| P-17 | Simplicity and dependencies | PASS | Net removal of code: 27 overrides, the sort option, five classes and `firstFailure`. No new dependency or build change; the guards use Spring's classpath scanner |
| P-18 | Modules build standalone | PASS | oms-core only; `./gradlew check` in oms-core is green |
| P-19 | Documentation follows behaviour | PASS | Updated `framework/task-orchestrator.md`, `domain/concepts/execution-reporting.md`, `architecture/illustrations/task-orchestration-diagrams.md` and `framework/validation-engine.md` (two `getOrder()` sample overrides removed), plus `oms-core/.../service/execution/README.md`. `okf-check`: 0 errors |

## Independent Review

spec-reviewer verdict: **MET**. There were no blocking or major findings and four minor ones:

1. **[minor] The `resultId` a real processor fills is not asserted** (create, order lifecycle, fill,
   correction). Handler tests mock the processors.
   **Fixed.**
   - `OrderLifecycleCommandProcessorTest#accept_onUnackOrder_…` now asserts `getOrderId()` and
     `getResultId()`.
   - `ExecutionLifecycleIntegrationTest`'s `liveOrder` and `fill` helpers assert `resultId` for
     create, accept and fill, plus the fill's `orderId`. They run in all 9 tests.
   - `ExecutionCorrectionIntegrationTest#correctionReplacesTheExecution` asserts that the REST
     response's `id` is the correcting execution.
2. **[minor] The AC-4 result-type guard only inspects nested `*Result` classes of
   `*CommandProcessor`s and their `process` return types**, so a top-level copied class would
   pass. **Accepted as is.**
   - A top-level copy is only a "processor result class" if a processor returns it, and the guard
     requires every public `process` to return `ProcessorResult`.
   - The other `*Result` types under `service` (`EndOfDayResult`, `OrderSearchResult`,
     `OutboxRelay.BatchResult`, `EventLogReconciler.Result`) are unrelated.
   - SPEC-0109 may fold this into its ArchUnit suite.
3. **[minor] A stale "6-Task Pipeline" `@see` label in `ExecutionCommandProcessor`.**
   **Fixed:** the label now reads "Execution Reporting - Task Pipeline".
4. **[minor] In the first verify run `:test` was UP-TO-DATE**, so only `:integrationTest`
   executed. **Resolved:** the review fixes changed test sources, so `:test` executed again on
   the final code, in the verify run at 10:15Z with the same fingerprint as the final run (see
   Automated Evidence).

## Automated Evidence

`evidence/last-run.json`:

- Ran at 2026-12-05T10:41:40Z, module oms-core, result **pass**, fingerprint `d21b19da06798943`.
- Policy check: PASS, with no errors or warnings.
- `./gradlew check`: exit 0 after 735 s (`evidence/oms-core-1.log`).

Totals:

- `integrationTest`: executed in this run, 403 tests, 0 failures, 0 errors, 0 skipped.
- `test`: 728 tests, 0 failures, 0 errors, 1 skipped. The skip is `LoadSuiteRunnerTest`, the opt-in
  load suite, skipped before this ticket too.
  - `:test` was UP-TO-DATE in this run.
  - Its results were written at 10:15Z by the previous verify run, on the same fingerprint
    `d21b19da06798943`, so they are valid for the final code.
  - That earlier run failed only in `integrationTest`: `PointerOutboxIntegrationTest` (3) and
    `ProjectionIntegrationTest` (1), on Kafka send timeouts. Both classes passed when re-run alone
    and passed in this run.
- An earlier full run before the review fixes failed only
  `TwoInstanceIntegrationTest#exactlyOneRelayLeaderAndTakeover`, a relay takeover timeout. It
  passed alone and in both later runs.

`okf-check oms-knowledge-base`: 0 errors. The 223 warnings are existing drift warnings on unrelated
pages.

## Follow-ups

- SPEC-0109: fold `PipelineDeclarationGuardTest` into the ArchUnit suite. If wanted, widen the
  result-type rule to top-level `*Result` types returned by processors.
- Flaky under machine load: `TwoInstanceIntegrationTest#exactlyOneRelayLeaderAndTakeover`, and
  `PointerOutboxIntegrationTest` / `ProjectionIntegrationTest` (Kafka send timeouts). Each failed
  once in a full run and passed when re-run alone. None exercises code changed here. They are worth
  a stability ticket.

## Verdict

Verdict: GOAL MET
