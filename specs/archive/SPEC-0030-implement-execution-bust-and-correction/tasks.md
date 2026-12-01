# Tasks — SPEC-0030: Implement execution bust and correction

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

- [x] **T-1** Contracts: optional `orderId` on `ExecutionBustCmd`/`ExecutionWhackCmd`, new `ExecutionCorrectCmd`, `execRefId` on `Execution`/`OrderExecution` (Avro); the three commands and `Execution.execRefId` in the cmd API 3.7.0; `CHILD_EXEC_BUST`, `CHILD_EXEC_CORRECT` and `ExecutionDto.execRefId` in the query API 2.11.0; contract tests and the `ExecutionCorrectCmd` baseline first (AC-1, AC-4, AC-5, AC-8)
  - files: oms-contracts/src/main/avro/ExecutionBustCmd.avsc, oms-contracts/src/main/avro/ExecutionWhackCmd.avsc, oms-contracts/src/main/avro/ExecutionCorrectCmd.avsc, oms-contracts/src/main/avro/Execution.avsc, oms-contracts/src/main/avro/OrderExecution.avsc, oms-contracts/src/main/openapi/oms-cmd-api.yml, oms-contracts/src/main/openapi/oms-query-api.yml, oms-contracts/src/test/java/org/example/common/contracts/CommandSchemaTest.java, oms-contracts/src/test/java/org/example/common/contracts/OrderEventContractTest.java, oms-contracts/src/test/java/org/example/common/contracts/registry/SchemaRegistrarTest.java, oms-contracts/src/test/resources/compat/commands/ExecutionCorrectCmd.avsc
  - verify: `cd oms-contracts && ./gradlew clean build` passes
- [x] **T-2** Events and mappers: `Event.CHILD_EXEC_BUST`, `CHILD_EXEC_CORRECT`; `execRefId` mapped on the execution messages and `ExecutionDto`; mapper tests first (AC-1, AC-5)
  - files: oms-core/src/main/java/org/example/oms/model/Event.java, oms-core/src/main/java/org/example/oms/mapper/ExecutionMessageMapper.java, oms-core/src/main/java/org/example/oms/mapper/OrderExecutionMessageMapper.java, oms-core/src/main/java/org/example/oms/mapper/OrderMapper.java, oms-core/src/test/java/org/example/oms/mapper/ExecutionMessageMapperTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.mapper.*'` passes
- [x] **T-3** Appender: `appendExecutionLifecycleEvent` with the correcting execution, the bust H record as a full `Execution` payload, the correction pointer, no own `OrderExecution` staging (D2, D4); `OrderEventAppenderTest` updated first (AC-1, AC-4, AC-5)
  - files: oms-core/src/main/java/org/example/oms/service/OrderEventAppender.java, oms-core/src/main/java/org/example/oms/service/ExecutionLifecycleEffect.java, oms-core/src/test/java/org/example/oms/service/OrderEventAppenderTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.OrderEventAppenderTest' --tests 'org.example.oms.integration.EventSourcingIntegrationTest'` passes
- [x] **T-4** Bust and whack on one order: `ExecutionBustIntegrationTest` (AC-1 to AC-4, AC-6 REST, AC-7 REST, AC-10) and `ValidateExecutionLifecycleTaskTest` first; then `ExecutionLifecycleCommandProcessor`, `ExecutionLifecycleAction`, the three tasks, the dispatcher route and `orderIdOf` (AC-1, AC-2, AC-3, AC-4, AC-6, AC-7, AC-10)
  - files: oms-core/src/test/java/org/example/oms/integration/ExecutionBustIntegrationTest.java, oms-core/src/test/java/org/example/oms/service/execution/ValidateExecutionLifecycleTaskTest.java, oms-core/src/main/java/org/example/oms/service/execution/ExecutionLifecycleCommandProcessor.java, oms-core/src/main/java/org/example/oms/service/execution/ExecutionLifecycleAction.java, oms-core/src/main/java/org/example/oms/service/execution/ExecutionCorrection.java, oms-core/src/main/java/org/example/oms/service/execution/tasks/ValidateExecutionLifecycleTask.java, oms-core/src/main/java/org/example/oms/service/execution/tasks/ApplyExecutionLifecycleTask.java, oms-core/src/main/java/org/example/oms/service/execution/tasks/RecordExecutionLifecycleTask.java, oms-core/src/main/java/org/example/oms/service/command/CommandDispatcher.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.ExecutionBustIntegrationTest' --tests 'org.example.oms.service.execution.*' --tests 'org.example.oms.service.command.*'` passes
- [x] **T-5** Correction: `ExecutionCorrectionIntegrationTest` first; then the correction path in validation, apply and record (AC-5, AC-6)
  - files: oms-core/src/test/java/org/example/oms/integration/ExecutionCorrectionIntegrationTest.java, oms-core/src/main/java/org/example/oms/service/execution/tasks/ValidateExecutionLifecycleTask.java, oms-core/src/main/java/org/example/oms/service/execution/tasks/ApplyExecutionLifecycleTask.java, oms-core/src/main/java/org/example/oms/service/execution/tasks/RecordExecutionLifecycleTask.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.ExecutionCorrectionIntegrationTest' --tests 'org.example.oms.service.execution.*'` passes
- [x] **T-6** Kafka path: `CommandListenerTest` mappings and `ExecutionLifecycleKafkaIntegrationTest` first; then the `CommandListener` mapping (AC-6, AC-7)
  - files: oms-core/src/test/java/org/example/oms/config/CommandListenerTest.java, oms-core/src/test/java/org/example/oms/integration/ExecutionLifecycleKafkaIntegrationTest.java, oms-core/src/main/java/org/example/oms/config/CommandListener.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.config.CommandListenerTest' --tests 'org.example.oms.integration.ExecutionLifecycleKafkaIntegrationTest' --tests 'org.example.oms.api.*'` passes
- [x] **T-7** Tree ripple: `ParentEffectsTest` rows and `ExecutionTreeRippleIntegrationTest` first; then `Kind.EXECUTION` in `ParentEffects`, both directions in `RippleToParentTask`, the client overfill refusal (AC-8, AC-10)
  - files: oms-core/src/test/java/org/example/oms/service/tree/ParentEffectsTest.java, oms-core/src/test/java/org/example/oms/integration/ExecutionTreeRippleIntegrationTest.java, oms-core/src/main/java/org/example/oms/service/tree/ParentEffects.java, oms-core/src/main/java/org/example/oms/service/tree/RippleToParentTask.java, oms-core/src/main/java/org/example/oms/service/execution/tasks/ValidateExecutionLifecycleTask.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.tree.*' --tests 'org.example.oms.integration.ExecutionTreeRippleIntegrationTest' --tests 'org.example.oms.integration.OrderTreeRippleIntegrationTest' --tests 'org.example.oms.integration.Client*'` passes
- [x] **T-8** Concurrency and projection rebuild: `ExecutionLifecycleConcurrencyIntegrationTest` and `ProjectionRebuildIntegrationTest#rebuildIncludesBustsAndCorrections` first; then `ProjectionRebuilder` replaying `EXEC_*` events (AC-9, AC-10)
  - files: oms-core/src/test/java/org/example/oms/integration/ExecutionLifecycleConcurrencyIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/ProjectionRebuildIntegrationTest.java, oms-core/src/main/java/org/example/oms/projection/ProjectionRebuilder.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.ExecutionLifecycleConcurrencyIntegrationTest' --tests 'org.example.oms.integration.ProjectionRebuildIntegrationTest' --tests 'org.example.oms.projection.*'` passes
- [x] **T-9** Knowledge base: the pages listed in the design (no AC; P-19)
  - files: oms-knowledge-base/capabilities/execution-processing.md, oms-knowledge-base/capabilities/use-cases/UC-006-correct-execution.md, oms-knowledge-base/capabilities/functional-requirements/FR-015-bust-executions.md, oms-knowledge-base/capabilities/functional-requirements/FR-016-whack-executions.md, oms-knowledge-base/domain/model/execution.md, oms-knowledge-base/domain/concepts/execution-reporting.md, oms-knowledge-base/domain/model/order-event.md, oms-knowledge-base/domain/interfaces/command-api.md, oms-knowledge-base/domain/interfaces/message-api.md, oms-knowledge-base/domain/interfaces/query-api.md, oms-knowledge-base/capabilities/order-capture.md, oms-knowledge-base/domain/concepts/booking-integration.md, oms-knowledge-base/architecture/technical-debt/technical-debt-register.md, oms-knowledge-base/architecture/concepts/target-architecture.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports no errors and `node --test tools/okf-check/test/*.test.mjs` passes
- [x] **T-10** Run spec verify (all ACs)
  - files: (none)
  - verify: `node specs/tools/spec.mjs verify SPEC-0030` exits 0
- [x] **T-11** REST refusals as problem details (D9): assert `urn:oms:error:execution-refused` in `ExecutionBustIntegrationTest` and `ExecutionCorrectionIntegrationTest`, unknown order for whack and correction too, and `avgPx` in the concurrency test first; then the controller case; drop `ExecutionLifecycleResult.notFound` (AC-6, AC-9)
  - files: oms-core/src/test/java/org/example/oms/integration/ExecutionBustIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/ExecutionCorrectionIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/ExecutionLifecycleConcurrencyIntegrationTest.java, oms-core/src/main/java/org/example/oms/api/CommandController.java, oms-core/src/main/java/org/example/oms/service/execution/ExecutionLifecycleCommandProcessor.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.Execution*' --tests 'org.example.oms.api.*'` passes
- [x] **T-12** The corrected execution on `oms_executions` (D10): its G record with `execRefId` = itself asserted in `ExecutionCorrectionIntegrationTest` and `ExecutionLifecycleIntegrationTest` first; then the appender stages it (AC-5)
  - files: oms-core/src/test/java/org/example/oms/integration/ExecutionCorrectionIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/ExecutionLifecycleIntegrationTest.java, oms-core/src/main/java/org/example/oms/service/OrderEventAppender.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.ExecutionCorrectionIntegrationTest' --tests 'org.example.oms.integration.ExecutionLifecycleIntegrationTest' --tests 'org.example.oms.integration.ProjectionRebuildIntegrationTest'` passes
- [x] **T-13** Live status in oms-streaming-service (D10): `ExecutionMessageMapperTest#statusFollowsExecRefId` first; then `statusOf` reads ExecType and `execRefId` (AC-5)
  - files: oms-streaming-service/src/test/java/org/example/streaming/mapper/ExecutionMessageMapperTest.java, oms-streaming-service/src/main/java/org/example/streaming/mapper/ExecutionMessageMapper.java
  - verify: `cd oms-streaming-service && ./gradlew test` passes
- [x] **T-14** Bust under a pending client cancel (D11): `ExecutionTreeRippleIntegrationTest#bustReopeningUnderPendingCancelResolvesAsRefused` first; then the resolver's reason; fix the stale javadoc in `ParentEffects` and `RippleToParentTask` (AC-8)
  - files: oms-core/src/test/java/org/example/oms/integration/ExecutionTreeRippleIntegrationTest.java, oms-core/src/main/java/org/example/oms/service/tree/PendingRequestResolver.java, oms-core/src/main/java/org/example/oms/service/tree/ParentEffects.java, oms-core/src/main/java/org/example/oms/service/tree/RippleToParentTask.java, oms-core/src/test/java/org/example/oms/service/tree/PendingRequestResolverTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.ExecutionTreeRippleIntegrationTest' --tests 'org.example.oms.integration.ClientCancelFanOutIntegrationTest' --tests 'org.example.oms.service.tree.*'` passes
- [x] **T-15** Knowledge base for D9–D11: refusals as problem details and the REST validation path, the record rule for consumers, the reopened-order resolution (no AC; P-19)
  - files: oms-knowledge-base/capabilities/execution-processing.md, oms-knowledge-base/domain/interfaces/message-api.md, oms-knowledge-base/domain/interfaces/command-api.md, oms-knowledge-base/capabilities/real-time-streaming.md, oms-knowledge-base/capabilities/order-cancellation.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports no errors and `node --test tools/okf-check/test/*.test.mjs` passes
- [x] **T-16** Run spec verify again (all ACs)
  - files: (none)
  - verify: `node specs/tools/spec.mjs verify SPEC-0030` exits 0

## Notes

- T-1 comes first: every oms-core task compiles against the regenerated models.
- T-4 builds the pipeline for bust and whack; T-5 adds the correction path to the same tasks.
- **T-2 changed a test helper.** `AvroPayloadCodecTest.encodeWith` wrote fields by position, which
  was only right while the removed field (`tradeDate`) was the last one; `execRefId` now follows it.
  It copies values by field name, so an older schema may lack any field.
- **T-3 changed SPEC-0044's `ExecutionLifecycleIntegrationTest` on purpose (D2).** The bust and whack
  tests now read the H record on `oms_executions`; the correction test passes a correcting
  execution, as a correction always has one now. The appender takes `ExecutionMessageMapper`
  instead of the `OrderExecution` mapper and topic, which only that staging used.
- **T-8: the rebuild reports distinct rows.** With busts replayed, a busted execution's row is
  projected twice (its fill, then its bust); `ProjectionRebuilder.rebuild` now returns the number of
  rows it leaves, one per execution, so `$.rows` still equals the projection's size.
- **T-9 also touched pages and a check beyond the design's list.** `capabilities/index.md`, the use-case
  and requirement indexes follow the new status. The okf coverage test
  (`tools/okf-check/test/kb-coverage.test.mjs`) finds dispatched commands in the dispatcher and the
  processors' `supports`; it now reads `ExecutionLifecycleCommandProcessor` too, and its check that
  bust has no handler became a check that it has one.
- **T-11 to T-16 came from the independent review** (design reopened for D9–D11, reviewed and
  unblocked 2026-11-30). oms-streaming-service joined the modules for D10. The unused
  `ExecutionLifecycleResult.notFound` was removed (review finding 7).
