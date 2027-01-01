# Tasks — SPEC-0191: Publish order executions without a projection table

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
> - [ ] **T-1** Imperative summary (AC-1, AC-2)
>   - files: path/one.java, path/two.yaml
>   - verify: `./gradlew test --tests 'org.omslab.core…SomeTest'` passes
> ```
>
> Every AC must be covered by at least one task, and every task needs a `verify:` line. Tasks may
> be added during implementation; record why under Notes.

## Tasks

Paths are below `oms-core/src/main/java/org/omslab/core/` (code) and `oms-core/src/test/java/org/omslab/core/` (tests)
unless they start with a module. `IT` is short for `org.omslab.core.integration`.

- [x] **T-1** Pin the published message before anything changes: one `OrderExecution` with its key and every field after a fill, a bust, a whack and a correction (AC-1, AC-3)
  - files: integration/OrderExecutionPublicationIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests '*.OrderExecutionPublicationIntegrationTest'` passes on the unchanged production code
- [x] **T-2** Remove `/executions` and `ExecutionViewDto` from the query API, version 4.0.0, and the code that served them; `ExecutionViewController` becomes `ExecutionQueryController` (AC-7)
  - files: oms-contracts/src/main/openapi/oms-query-api.yml, oms-contracts `ExecutionSearchContractTest` (was `ExecutionViewContractTest`), `DecimalPrecisionContractTest`; api/ExecutionQueryController.java, service/OrderExecutionProjectionQueryService.java, service/ExecutionOrder.java, mapper/ExecutionViewDtoMapper.java, security/AccountEntitlementSpecifications.java; integration/ExecutionViewQueryIntegrationTest.java and the tests that call the path
  - verify: `cd oms-contracts && ./gradlew build` passes, and `cd oms-core && ./gradlew compileTestJava` compiles
- [x] **T-3** Replace `ProjectTask` with `StageOrderExecutionTask` in both pipelines and move `StagedMessage` to package `service` (AC-1, AC-3)
  - files: service/execution/tasks/StageOrderExecutionTask.java, service/execution/ExecutionCommandProcessor.java, service/execution/ExecutionLifecycleCommandProcessor.java, service/StagedMessage.java, service/OrderEventAppender.java; service/execution/tasks/StageOrderExecutionTaskTest.java, service/CommandPipelineSequenceTest.java, service/TaskFaultPropagationTest.java
  - verify: `cd oms-core && ./gradlew test --tests '*.StageOrderExecutionTaskTest' --tests '*.CommandPipelineSequenceTest' --tests '*.TaskFaultPropagationTest'` passes
- [x] **T-4** Remove package `projection` with the rebuild endpoint and its exposure, the entity and its repository; adapt the tests that spied on or read them (AC-7)
  - files: projection/*, model/OrderExecutionProjectionRow.java, repository/OrderExecutionProjectionRepository.java, config/SecurityConfig.java (comment), oms-core/src/main/resources/application.yml, application-query.yml; the integration tests that use them
  - verify: `cd oms-core && ./gradlew test` passes, and no main or test code names a removed class
- [x] **T-5** Prove that a failure after staging rolls the fill back, and that both removed endpoints answer 404 (AC-2, AC-7)
  - files: integration/OrderExecutionStagingIntegrationTest.java (replaces ProjectionIntegrationTest), integration/OperatorAccessIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests '*.OrderExecutionStagingIntegrationTest' --tests '*.OperatorAccessIntegrationTest' --tests '*.OrderExecutionPublicationIntegrationTest'` passes
- [x] **T-6** Changelog 038: unpublish and drop the table and its sequence, with a rollback that restores the exact structure; take the table out of archiving and replica verification (AC-4, AC-6)
  - files: oms-core/src/main/resources/db/changelog/038-drop-order-execution-projection.yaml, db.changelog-master.yaml, archive/RetentionJob.java, archive/ReplicaVerifier.java; integration/ProjectionTableRemovalIntegrationTest.java, LiquibaseMigrationIntegrationTest.java, OrderExecutionProjectionRenameMigrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests '*.ProjectionTableRemovalIntegrationTest.rollbackRestoresTheSchema' --tests '*.LiquibaseMigrationIntegrationTest' --tests '*.OrderExecutionProjectionRenameMigrationTest'` passes
- [x] **T-7** `ReplicaSchema` drops the table on the replica only once the replica has caught up (AC-4)
  - files: archive/ReplicaSchema.java, archive/ReplicaConfig.java, archive/ReplicationHeartbeat.java; integration/ProjectionTableRemovalIntegrationTest.java, InstrumentReplicationIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests '*.ProjectionTableRemovalIntegrationTest' --tests '*.InstrumentReplicationIntegrationTest'` passes
- [x] **T-8** Replication, the query service and archiving work without the table (AC-5, AC-6)
  - files: integration/QueryServiceReplicaIntegrationTest.java, ReplicaIntegrationTest.java, AbstractArchiveIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests '*.QueryServiceReplicaIntegrationTest' --tests '*.ReplicaIntegrationTest' --tests '*.RetentionJobIntegrationTest'` passes
- [x] **T-9** Every other test that locked, listed or read the table works without it, with its assertions kept (AC-1, AC-4)
  - files: the integration tests named in the design under More tests and Risks, load/LoadSuiteRunnerTest.java
  - verify: `cd oms-core && ./gradlew integrationTest` for each adapted class passes, and `order_execution_projection` is left only in changelogs and migration tests
- [x] **T-10** Remove the rebuild panel from the dashboard and the table, endpoint and panel from the scripts (AC-7)
  - files: oms-core/grafana/dashboards/oms-overview.json, oms-core/scripts/dashboard-panel-check.ps1, lgtm-smoke-test.ps1, db-cleanup.ps1, integration-load-harness.ps1, OmsAuth.psm1
  - verify: the dashboard is valid JSON with one panel less, and `grep -ri 'projection' oms-core/grafana oms-core/scripts` finds nothing about the removed parts
- [x] **T-11** Knowledge base: move the content of the two deleted pages, delete FR-054 and FR-069, and correct every page the design lists, with a log entry
  - files: oms-knowledge-base/**
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` and `node tools/docs-check/docs-check.mjs` exit 0
- [x] **T-12** Documentation outside the knowledge base: READMEs, the two SVG images, the okf-check example, finding 16 and T-15 in the review report
  - files: README.md, oms-core/README.md, oms-core/docs/images/*.svg, tools/okf-check/test/kb-coverage.test.mjs, specs/docs/oms-core-architecture-review-2026-12-30.md
  - verify: `node --test tools/okf-check/test/*.test.mjs` passes and `node tools/docs-check/docs-check.mjs` exits 0
- [x] **T-13** Run the policy check
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

- T-1 comes before the contract, against the usual order: it must be green on the old code to prove that the message does
  not change.
- T-2 to T-4 each leave oms-core compiling, tests included. The integration tests touched there run in T-5 to T-9.
