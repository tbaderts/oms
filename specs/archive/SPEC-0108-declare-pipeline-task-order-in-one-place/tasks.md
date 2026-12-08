# Tasks — SPEC-0108: Declare pipeline task order in one place

> **Stage 3 of 3 — the executable plan.** The implement stage works top to bottom and ticks each
> box only when its `verify:` check passes. Keep tasks small (one focused change, about one
> red→green cycle) and in dependency order:
>
> 1. Contracts (oms-contracts) and regeneration
> 2. Migration (new Liquibase changelog)
> 3. Behaviour, one task per AC or slice: write the failing test, implement, make it green
> 4. Wiring: API, messaging, configuration
> 5. Observability (logs, metrics)
> 6. Knowledge base and docs
> 7. Full verification (`spec verify`)
>
> Format, which the gate parses:
>
> ```
> - [ ] **T-1** Imperative summary (AC-1, AC-2)
>   - files: path/one.java, path/two.yaml
>   - verify: `./gradlew test --tests 'org.example.oms…SomeTest'` passes
> ```
>
> Every AC must be covered by at least one task, and every task needs a `verify:` line. Tasks may
> be added during implementation; record why under Notes.

## Tasks

- [x] **T-1** Write `TaskPipelineTest` rejection tests, then add `TaskPipeline#validate()` (empty, `null` at 1-based position, same instance twice by identity; messages name the pipeline and the task) and `TaskPipeline.of(name, tasks...)`; make `build()` on the pipeline and on `Builder` return `validate()` (AC-3)
  - files: oms-core/src/test/java/org/example/common/orchestration/TaskPipelineTest.java, oms-core/src/main/java/org/example/common/orchestration/TaskPipeline.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.common.orchestration.TaskPipelineTest'` passes; `rejectsEmptyDeclaration`, `rejectsNullTask` and `rejectsSameTaskTwice` were red before the change
- [x] **T-2** Write `TaskPipelineTest#orchestratorRefusesMalformedPipelineBeforeRunningAnything` and rewrite `TaskOrchestratorTest#testExecuteEmptyPipeline`/`#testPipelineExecutionTime` into `#rejectsEmptyPipeline` (the timing assertion moves to the single-task test); then make `pipeline.validate()` the first statement of `TaskOrchestrator#execute` (AC-3, AC-6)
  - files: oms-core/src/test/java/org/example/common/orchestration/TaskPipelineTest.java, oms-core/src/test/java/org/example/common/orchestration/TaskOrchestratorTest.java, oms-core/src/main/java/org/example/common/orchestration/TaskOrchestrator.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.common.orchestration.*'` passes, and `git diff --quiet -- oms-core/src/test/java/org/example/common/orchestration/TaskOrchestratorObservationTest.java` exits 0 (observation test unchanged)
- [x] **T-3** Write `CommandPipelineSequenceTest` (five methods; recording observation handler; task mocks with real `getName()`; sequences pinned to the design's "runs today" column); then replace each processor's private `buildPipeline()` with a public `pipeline()` returning `TaskPipeline.of(<same name>, <tasks in that order>)`, turning inline task FQNs into imports. Constructors unchanged (AC-1, AC-6)
  - files: oms-core/src/test/java/org/example/oms/service/CommandPipelineSequenceTest.java, oms-core/src/main/java/org/example/oms/service/command/OrderCreateCommandProcessor.java, oms-core/src/main/java/org/example/oms/service/place/OrderPlaceCommandProcessor.java, oms-core/src/main/java/org/example/oms/service/lifecycle/OrderLifecycleCommandProcessor.java, oms-core/src/main/java/org/example/oms/service/execution/ExecutionCommandProcessor.java, oms-core/src/main/java/org/example/oms/service/execution/ExecutionLifecycleCommandProcessor.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.CommandPipelineSequenceTest' --tests 'org.example.oms.service.lifecycle.OrderLifecycleCommandProcessorTest'` passes
- [x] **T-4** Write `TaskPipelineTest#declarationOrderAloneDecidesExecutionOrder` and `PipelineDeclarationGuardTest#taskDeclaresNoGetOrder`, `#noTaskImplementationDeclaresGetOrder`, `#taskPipelineHasNoSortByOrder` (Spring classpath scanner, no new dependency); then delete `Task#getOrder()`, every override with its order comment, and `sortByOrder` (field, both setters, the sort, the `Comparator` import); delete the order-number assertions in `CheckExpectedVersionTaskTest` and `ProjectTaskTest` (AC-2, AC-4)
  - files: oms-core/src/test/java/org/example/common/orchestration/TaskPipelineTest.java, oms-core/src/test/java/org/example/oms/service/PipelineDeclarationGuardTest.java, oms-core/src/main/java/org/example/common/orchestration/Task.java, oms-core/src/main/java/org/example/common/orchestration/TaskPipeline.java, every task class under oms-core/src/main/java/org/example/oms/service/ that overrides getOrder, oms-core/src/test/java/org/example/oms/service/command/tasks/CheckExpectedVersionTaskTest.java, oms-core/src/test/java/org/example/oms/service/execution/tasks/ProjectTaskTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.common.orchestration.*' --tests 'org.example.oms.service.CommandPipelineSequenceTest' --tests '*CheckExpectedVersionTaskTest' --tests '*ProjectTaskTest' --tests 'org.example.oms.service.PipelineDeclarationGuardTest'` passes (only the three guard methods exist yet), and `git grep -nE "int getOrder\(\)|sortByOrder" -- oms-core/src` prints nothing
- [x] **T-5** Write `PipelineDeclarationGuardTest#processorsShareOneResultType` (red), then add `org.example.oms.service.ProcessorResult` (`@Value @Builder`: success, duplicate, notFound, orderId, resultId, eventVersion, errorMessage, action `Enum<?>`, order, execution) exactly as in the design (AC-4)
  - files: oms-core/src/test/java/org/example/oms/service/PipelineDeclarationGuardTest.java, oms-core/src/main/java/org/example/oms/service/ProcessorResult.java
  - verify: `cd oms-core && ./gradlew compileJava` succeeds, and `./gradlew test --tests 'org.example.oms.service.PipelineDeclarationGuardTest'` fails only in `processorsShareOneResultType` (red until T-8)
- [x] **T-6** Migrate `OrderCreateCommandProcessor` and `OrderPlaceCommandProcessor` to return `ProcessorResult` (values per the design's per-processor table: a refused create has `orderId = null`; place puts the client order in `orderId` and the market order in `resultId`); delete `OrderCreateResult`/`OrderPlaceResult`; adapt their registry handlers (SPEC-0106, or `CommandDispatcher#route` if 0106 has not landed) and the test set-ups (`clientOrderId` → `orderId`, `marketOrderId` → `resultId`), assertions untouched (AC-4, AC-5)
  - files: oms-core/src/main/java/org/example/oms/service/command/OrderCreateCommandProcessor.java, oms-core/src/main/java/org/example/oms/service/place/OrderPlaceCommandProcessor.java, the SPEC-0106 registry handler class(es) or oms-core/src/main/java/org/example/oms/service/command/CommandDispatcher.java, oms-core/src/test/java/org/example/oms/api/CommandControllerWebMvcTest.java, oms-core/src/test/java/org/example/oms/service/command/CommandDispatcherTest.java, oms-core/src/test/java/org/example/oms/config/CommandListenerTest.java
  - verify: `cd oms-core && ./gradlew compileTestJava test --tests 'org.example.oms.api.CommandControllerWebMvcTest' --tests 'org.example.oms.service.command.CommandDispatcherTest' --tests 'org.example.oms.config.CommandListenerTest'` passes, and `git diff -U0 -- oms-core/src/test` changes no `assert`, `verify(` or `andExpect` line
- [x] **T-7** Migrate `OrderLifecycleCommandProcessor` to `ProcessorResult` (orderId = resultId = the order, action); delete `OrderLifecycleResult`; adapt its registry handlers and the declared types in `OrderLifecycleCommandProcessorTest`, `OrderLifecycleIntegrationTest`, `OrderVersionIntegrationTest`, `PublishedEventSequenceIntegrationTest` and the dispatcher, controller and listener test set-ups (AC-4, AC-5)
  - files: oms-core/src/main/java/org/example/oms/service/lifecycle/OrderLifecycleCommandProcessor.java, the SPEC-0106 registry handler class(es) or CommandDispatcher.java, oms-core/src/test/java/org/example/oms/service/lifecycle/OrderLifecycleCommandProcessorTest.java, oms-core/src/test/java/org/example/oms/integration/OrderLifecycleIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/OrderVersionIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/PublishedEventSequenceIntegrationTest.java, CommandControllerWebMvcTest.java, CommandDispatcherTest.java, CommandListenerTest.java
  - verify: `cd oms-core && ./gradlew compileTestJava test --tests 'org.example.oms.service.lifecycle.OrderLifecycleCommandProcessorTest' --tests 'org.example.oms.service.command.CommandDispatcherTest' --tests 'org.example.oms.api.CommandControllerWebMvcTest' --tests 'org.example.oms.config.CommandListenerTest'` passes
- [x] **T-8** Migrate `ExecutionCommandProcessor` (orderId, resultId = exec id, order, execution; refusal reason via `PipelineResults.refusalReason(result, context, "Execution processing failed")`) and `ExecutionLifecycleCommandProcessor` (resultId = correcting exec id or exec id, action) to `ProcessorResult`; delete `ExecutionProcessingResult`/`ExecutionLifecycleResult`; make the fill handler read `getOrderId()`/`getResultId()`; remove `CommandDispatcher#firstFailure` if unused; migrate `TestCommands#applyFill`, `CommandListenerTest#executionCreate_isDelegatedWithItsHeader` and `CommandDispatcherTest`'s fill case (AC-4, AC-5)
  - files: oms-core/src/main/java/org/example/oms/service/execution/ExecutionCommandProcessor.java, oms-core/src/main/java/org/example/oms/service/execution/ExecutionLifecycleCommandProcessor.java, the SPEC-0106 registry handler class(es) or CommandDispatcher.java, oms-core/src/test/java/org/example/oms/integration/TestCommands.java, CommandListenerTest.java, CommandDispatcherTest.java, CommandControllerWebMvcTest.java
  - verify: `cd oms-core && ./gradlew test` passes, with `PipelineDeclarationGuardTest#processorsShareOneResultType` now green, and `git grep -nE "OrderCreateResult|OrderPlaceResult|OrderLifecycleResult|ExecutionProcessingResult|ExecutionLifecycleResult" -- oms-core/src` prints nothing
- [x] **T-9** Prove the flows behave as before: run the full oms-core integration suite (Docker required) with no change to any integration-test assertion (AC-5)
  - files: none (verification only)
  - verify: `cd oms-core && ./gradlew integrationTest` passes, including `OrderLifecycleIntegrationTest`, `EventSourcingIntegrationTest`, `CommandLogIntegrationTest`, `CommandLogKafkaIntegrationTest`, `PublishedEventSequenceIntegrationTest`, `OrderVersionIntegrationTest`, `ExecutionLifecycleIntegrationTest` and `ExchangeWorkflowIntegrationTest`
- [x] **T-10** Update the knowledge base and the code README: "the declaration is the order" with `TaskPipeline.of(...)`, the validation rules, how to insert a task (edit `pipeline()` and `CommandPipelineSequenceTest`), `ProcessorResult`; drop `getOrder()`, `sortByOrder` and "(Order: NNN)" (P-19)
  - files: oms-knowledge-base/framework/task-orchestrator.md, oms-knowledge-base/domain/concepts/execution-reporting.md, oms-knowledge-base/architecture/illustrations/task-orchestration-diagrams.md, oms-core/src/main/java/org/example/oms/service/execution/README.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0, and `git grep -nE "getOrder\(\)|sortByOrder|Order: [0-9]+"` on those four files finds no task-ordering reference
- [x] **T-11** Run spec verify
  - verify: `node specs/tools/spec.mjs verify SPEC-0108` exits 0

## Notes

- Assumes SPEC-0107 and SPEC-0106 are done (implementation order 0107 → 0106 → 0108). The registry handler files are whatever 0106 implemented; if 0106 has not landed, T-6..T-8 edit `CommandDispatcher#route` instead (design A1).
- T-3 lands before T-4 so the pinned sequences protect the removal of the order numbers: `TaskPipeline.of` does not sort, and every declared list already equals today's sorted order.
- T-5 leaves one guard method red on purpose; T-6..T-8 each keep `compileTestJava` green, and T-8 turns the guard green.
- SPEC-0102/0103/0104 come next and add their tasks by inserting them into a `pipeline()` list and extending `CommandPipelineSequenceTest`.
- T-9 needs Docker (Testcontainers). No task commits; commits are the maintainer's.
- Implementation: `oms-knowledge-base/framework/validation-engine.md` also carried two `getOrder()` overrides in its code samples; they were removed with T-10 so no KB page teaches the numbering. `ExecutionLifecycleIntegrationTest`'s failure-message supplier read `getTaskResults()`, which `ProcessorResult` does not have; it now prints `getErrorMessage()` (the assertion itself is unchanged).
- Implementation: the registry handlers read `getResultId()` for every applied command, so the test set-ups that build a successful result set `resultId` as the processor does (the create and lifecycle ones set it equal to `orderId`). No assertion changed.
- T-9: the full `integrationTest` run passed 402 of 403; `TwoInstanceIntegrationTest#exactlyOneRelayLeaderAndTakeover` timed out ("Nothing published … within PT10S", relay leader takeover under machine load) and passed when re-run alone. It exercises no pipeline code changed here.
