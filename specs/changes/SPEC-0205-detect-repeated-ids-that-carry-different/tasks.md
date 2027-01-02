# Tasks — SPEC-0205: Detect repeated ids that carry different content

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
> 7. Last task: `Run the policy check` with verify: `node specs/tools/spec.mjs check` exits 0. The
>    full `spec verify` run comes at the verify stage, after the reviews
>
> Format, which the gate parses:
>
> ```
> - [x] **T-1** Imperative summary (AC-1, AC-2)
>   - files: path/one.java, path/two.yaml
>   - verify: `./gradlew test --tests 'org.omslab.core…SomeTest'` passes
> ```
>
> Every AC must be covered by at least one task, and every task needs a `verify:` line. Tasks may
> be added during implementation; record why under Notes.

## Tasks

- [x] **T-1** Describe the problem type `conflicting-repeat` in the command API and regenerate (AC-7)
  - files: oms-contracts/src/main/openapi/oms-cmd-api.yml
  - verify: `cd oms-contracts && ./gradlew build` passes
- [x] **T-2** Reproduce the lost fills over Kafka: write the integration tests of AC-1 to AC-6 and see the conflict tests fail, because the message is acknowledged (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-8)
  - files: oms-core/src/test/java/org/omslab/core/integration/ConflictingRepeatIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.omslab.core.integration.ConflictingRepeatIntegrationTest'` fails in the conflict tests (no dead letter, or a reason without "other content") and passes in the repeat tests
- [x] **T-3** Compare a stored command with a repeated one, test first (AC-3, AC-5, AC-6)
  - files: oms-core/src/main/java/org/omslab/core/service/command/CommandContent.java, oms-core/src/test/java/org/omslab/core/service/command/CommandContentTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.omslab.core.service.command.CommandContentTest'` passes
- [x] **T-4** Mark a conflict in the two deduplication tasks, test first (AC-1, AC-2, AC-3, AC-4, AC-5)
  - files: RepeatConflict, OrderTaskContext, OrderEventRepository, DeduplicateCommandTask, DeduplicateExecutionTask, DeduplicateExecutionTaskTest, OrderLifecycleCommandProcessorTest
  - verify: `cd oms-core && ./gradlew test --tests '*DeduplicateExecutionTaskTest' --tests '*OrderLifecycleCommandProcessorTest'` passes
- [x] **T-5** Carry the conflict to the dispatcher's outcome, and treat an id on another order of the tree as one (AC-1, AC-2, AC-5, AC-8)
  - files: PipelineResults, ProcessorResult, CommandDispatch, CommandRegistrations, the four processors, PipelineResultsTest, CommandRegistryTest
  - verify: `cd oms-core && ./gradlew test --tests 'org.omslab.core.service.*'` and `cd oms-core && ./gradlew integrationTest --tests 'org.omslab.core.integration.ConflictingRepeatIntegrationTest'` pass
- [x] **T-6** Answer a conflict over REST with its own 409, test first (AC-7, AC-8)
  - files: ConflictingRepeatException, CommandController, GlobalExceptionHandler, CommandControllerWebMvcTest, GlobalExceptionHandlerTest, DuplicateCommandIntegrationTest
  - verify: `cd oms-core && ./gradlew test --tests 'org.omslab.core.api.*'` and `cd oms-core && ./gradlew integrationTest --tests 'org.omslab.core.integration.DuplicateCommandIntegrationTest'` pass
- [x] **T-7** Adapt the existing tests that expect a conflict to be a duplicate (AC-2, AC-5, AC-7)
  - files: CommandLogKafkaIntegrationTest, EventSourcingIntegrationTest, ExchangeWorkflowIntegrationTest, OrderLifecycleIntegrationTest, ExecutionBustIntegrationTest
  - verify: `cd oms-core && ./gradlew integrationTest` with `--tests` for these five classes passes
- [x] **T-8** Update the knowledge base (AC-1, AC-5, AC-7)
  - files: the pages in design.md → Knowledge Base Updates
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base && node tools/docs-check/docs-check.mjs` exits 0
- [x] **T-9** Run the policy check
  - files: none
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

- T-2 only reproduces the defects: its check is that the conflict tests fail for the expected reason. T-5 makes them pass.
- The whole `integrationTest` suite and the stack scenarios run in `spec verify`.
