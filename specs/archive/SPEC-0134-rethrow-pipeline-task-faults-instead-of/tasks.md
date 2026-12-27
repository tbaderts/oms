# Tasks — SPEC-0134: Rethrow pipeline task faults instead of refusing commands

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

- [x] **T-1** Move the mocked-processor builder of `CommandPipelineSequenceTest` to test support, with a real orchestrator option and access to each mocked dependency by type (AC-2)
  - files: oms-core/src/test/java/org/example/oms/testsupport/MockedProcessors.java, oms-core/src/test/java/org/example/oms/service/CommandPipelineSequenceTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.CommandPipelineSequenceTest'` passes
- [x] **T-2** Write the failing `PipelineResultsTest` cases for faults and refusals, then add `PipelineFaultException` and `PipelineResults.rollBackAndRethrowFault` / `rethrowFault` with one shared cause-chain walk (AC-2, AC-7)
  - files: oms-core/src/test/java/org/example/oms/service/PipelineResultsTest.java, oms-core/src/main/java/org/example/oms/service/PipelineFaultException.java, oms-core/src/main/java/org/example/oms/service/PipelineResults.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.PipelineResultsTest'` passes, with `faultIsThrownWithItsTaskAndCause`, `faultWrappedByATaskIsThrown` and a refusal case in place of `otherFailuresAreLeftToTheCaller`
- [x] **T-3** Write the failing `ProcessorFaultTest` (`taskFaultIsThrown`, `createRethrowsAConcurrencyFailure`, `refusalIsReturnedNotThrown`, `duplicateFromTheConstraintIsARefusal`), then make the five processors call `PipelineResults.rollBackAndRethrowFault` first in their failure branch and drop their own rollback and rethrow lines (AC-2, AC-3, AC-7)
  - files: oms-core/src/test/java/org/example/oms/service/ProcessorFaultTest.java, oms-core/src/main/java/org/example/oms/service/command/OrderCreateCommandProcessor.java, oms-core/src/main/java/org/example/oms/service/place/OrderPlaceCommandProcessor.java, oms-core/src/main/java/org/example/oms/service/lifecycle/OrderLifecycleCommandProcessor.java, oms-core/src/main/java/org/example/oms/service/execution/ExecutionCommandProcessor.java, oms-core/src/main/java/org/example/oms/service/execution/ExecutionLifecycleCommandProcessor.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.ProcessorFaultTest' --tests 'org.example.oms.service.lifecycle.OrderLifecycleCommandProcessorTest'` passes
- [x] **T-4** Write the failing `PersistOrderTaskTest` cases and `ProcessorFaultTest#createWithAnotherIntegrityViolationIsAFault`, then extract `ConstraintViolations.names` from `OrderEventAppender` and narrow `PersistOrderTask`'s duplicate refusal to `uq_orders_session_cl_ord_id` (AC-8)
  - files: oms-core/src/test/java/org/example/oms/service/command/tasks/PersistOrderTaskTest.java, oms-core/src/test/java/org/example/oms/service/ProcessorFaultTest.java, oms-core/src/main/java/org/example/oms/service/ConstraintViolations.java, oms-core/src/main/java/org/example/oms/service/OrderEventAppender.java, oms-core/src/main/java/org/example/oms/service/command/tasks/PersistOrderTask.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.command.tasks.PersistOrderTaskTest' --tests 'org.example.oms.service.ProcessorFaultTest' --tests 'org.example.oms.service.OrderEventAppenderTest'` passes
- [x] **T-5** Write the failing `TaskFaultPropagationTest` (one method per task) and rewrite the failure tests of `PublishOrderEventTaskTest` and `ProjectTaskTest`, then remove the catch-log-wrap blocks from the six tasks (AC-9)
  - files: oms-core/src/test/java/org/example/oms/service/TaskFaultPropagationTest.java, oms-core/src/test/java/org/example/oms/service/command/tasks/PublishOrderEventTaskTest.java, oms-core/src/test/java/org/example/oms/service/execution/tasks/ProjectTaskTest.java, oms-core/src/main/java/org/example/oms/service/command/tasks/PersistOrderTask.java, oms-core/src/main/java/org/example/oms/service/command/tasks/PublishOrderEventTask.java, oms-core/src/main/java/org/example/oms/service/execution/tasks/PersistExecutionTask.java, oms-core/src/main/java/org/example/oms/service/execution/tasks/UpdateOrderTask.java, oms-core/src/main/java/org/example/oms/service/execution/tasks/PublishExecutionEventTask.java, oms-core/src/main/java/org/example/oms/service/execution/tasks/ProjectTask.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.TaskFaultPropagationTest' --tests 'org.example.oms.service.command.tasks.*' --tests 'org.example.oms.service.execution.tasks.*'` passes
- [x] **T-6** Write the failing `ProcessorFaultTest#oneErrorEventPerFault` and `#refusalWritesNoErrorEvent`, then remove the `Task failed` ERROR loop of `ExecutionCommandProcessor`, word its refusal line as a refusal, and correct the comments and Javadoc that describe the old behaviour (AC-9)
  - files: oms-core/src/test/java/org/example/oms/service/ProcessorFaultTest.java, oms-core/src/main/java/org/example/oms/service/execution/ExecutionCommandProcessor.java, oms-core/src/main/java/org/example/oms/service/command/OrderCreateCommandProcessor.java, oms-core/src/main/java/org/example/common/orchestration/TaskOrchestrator.java, oms-core/src/main/java/org/example/oms/service/command/CommandDispatcher.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.ProcessorFaultTest' --tests 'org.example.common.orchestration.*'` passes
- [x] **T-7** Add the listener test the goal names: a task fault leaves `CommandListener.handle` and counts `failed`, not `refused` (AC-1)
  - files: oms-core/src/test/java/org/example/oms/config/CommandListenerTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.config.CommandListenerTest'` passes, including `taskFaultLeavesTheListenerAndCountsFailed`
- [x] **T-8** Add the REST tests: a create's lock failure answers 409 retryable, and a task fault answers 500 even when its cause maps to 4xx (AC-3, AC-6)
  - files: oms-core/src/test/java/org/example/oms/api/CommandControllerWebMvcTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.api.CommandControllerWebMvcTest'` passes, including `orderCreate_lockFailure_returns409Retryable` and `taskFault_returns500EvenWhenItsCauseMapsTo4xx`
- [x] **T-9** Add the Kafka integration tests: a fault inside a task is retried and applied once, and a programming error inside a task is dead-lettered at once (AC-4, AC-5)
  - files: oms-core/src/test/java/org/example/oms/integration/CommandErrorPolicyIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.CommandErrorPolicyIntegrationTest'` passes, including `faultInsideATaskIsRetriedAndAppliedOnce` and `programmingErrorInsideATaskIsDeadLetteredAtOnce`
- [x] **T-10** Extend the REST integration test of a failing projection: the fill answers 500 and leaves only a FAILED command-log row (AC-6)
  - files: oms-core/src/test/java/org/example/oms/integration/ProjectionIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.ProjectionIntegrationTest'` passes
- [x] **T-11** Run the existing refusal tests unchanged, to show refusals behave as before (AC-7)
  - files: none
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.config.CommandListenerTest' --tests 'org.example.oms.api.CommandControllerWebMvcTest' --tests 'org.example.oms.service.execution.tasks.ValidateExecutionTaskTest'` and `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.ExpectedVersionIntegrationTest' --tests 'org.example.oms.integration.CommandLogIntegrationTest' --tests 'org.example.oms.integration.CommandLogKafkaIntegrationTest' --tests 'org.example.oms.integration.DuplicateCommandIntegrationTest'` pass, and `git diff --stat` shows none of these seven classes changed except the two that gained tests in T-7 and T-8
- [x] **T-12** Update the knowledge base: refusal and fault in the task orchestrator, exception handling, Kafka messaging and transaction handling pages, and the log entry (AC-1, AC-6)
  - files: oms-knowledge-base/framework/task-orchestrator.md, oms-knowledge-base/framework/exception-handling.md, oms-knowledge-base/architecture/patterns/kafka-messaging.md, oms-knowledge-base/architecture/patterns/transaction-handling.md, oms-knowledge-base/architecture/patterns/logging-and-tracing.md, oms-knowledge-base/log.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports 0 errors and `node tools/okf-check/check-kb-refs.mjs .` reports 0 findings
- [x] **T-13** Run spec verify
  - verify: `node specs/tools/spec.mjs verify SPEC-0134` exits 0
- [x] **T-14** Resolve the independent review's findings: throw an orchestrator failure that is not a task's, put the context's ids on the ERROR line, say a fault's cause once in the FAILED reason, show the constraint-name check on PostgreSQL, correct the knowledge base pages (AC-2, AC-7, AC-8, AC-9)
  - files: oms-core/src/main/java/org/example/common/orchestration/TaskOrchestrator.java, oms-core/src/main/java/org/example/oms/service/command/CommandDispatcher.java, oms-core/src/main/java/org/example/oms/service/command/tasks/PersistOrderTask.java, oms-core/src/main/java/org/example/oms/service/execution/tasks/ProjectTask.java, oms-core/src/test/java/org/example/common/orchestration/TaskOrchestratorObservationTest.java, oms-core/src/test/java/org/example/oms/service/command/CommandDispatcherTest.java, oms-core/src/test/java/org/example/oms/integration/EventSourcingIntegrationTest.java, oms-knowledge-base/framework/task-orchestrator.md, oms-knowledge-base/architecture/patterns/logging-and-tracing.md
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.common.orchestration.*' --tests 'org.example.oms.service.command.CommandDispatcherTest'` and `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.EventSourcingIntegrationTest'` pass, and `node specs/tools/spec.mjs verify SPEC-0134` exits 0

## Notes

- T-1 comes first because T-3, T-4 and T-6 build their processors with it.
- T-7 and T-8 are expected to pass as soon as they are written: the listener and the exception
  handler already treat an exception correctly. They pin the behaviour the goal names.
- T-9 and T-10 need Docker (Testcontainers) and the spied world's shared context.
- A peer session works on SPEC-0133 in the same tree: run T-9, T-10, T-11 and T-13 in a quiet window.
