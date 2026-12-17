# Tasks — SPEC-0135: Keep refused venue facts for an operator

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

- [x] **T-1** State final or kept on every command type: failing `CommandRegistryTest` cases first (six kept types, nine final, a type without the attribute fails to build), then `RefusalPolicy`, `CommandType.Builder.refusal`, `CommandRegistry.keepsRefusal` and the fifteen entries (AC-3)
  - files: oms-core/src/main/java/org/example/oms/service/command/RefusalPolicy.java, oms-core/src/main/java/org/example/oms/service/command/CommandType.java, oms-core/src/main/java/org/example/oms/service/command/CommandRegistry.java, oms-core/src/main/java/org/example/oms/service/command/CommandRegistrations.java, oms-core/src/test/java/org/example/oms/service/command/CommandRegistryTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.command.*'` passes
- [x] **T-2** Refuse a repeated fill before validation: failing `DeduplicateExecutionTaskTest` first, then `DeduplicateExecutionTask`, `OrderTaskContext.markAlreadyApplied`, the task as second step of `ExecutionCommandProcessor.pipeline()`, and the lookup removed from `PersistExecutionTask` (AC-4, AC-5)
  - files: oms-core/src/main/java/org/example/oms/service/execution/tasks/DeduplicateExecutionTask.java, oms-core/src/main/java/org/example/oms/model/OrderTaskContext.java, oms-core/src/main/java/org/example/oms/service/execution/ExecutionCommandProcessor.java, oms-core/src/main/java/org/example/oms/service/execution/tasks/PersistExecutionTask.java, oms-core/src/test/java/org/example/oms/service/execution/tasks/DeduplicateExecutionTaskTest.java, oms-core/src/test/java/org/example/oms/service/CommandPipelineSequenceTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.execution.*' --tests 'org.example.oms.service.CommandPipelineSequenceTest' --tests 'org.example.oms.service.ProcessorFaultTest'` passes
- [x] **T-3** Carry the repeat to the dispatch outcome: failing test first (a fill result with `alreadyApplied` becomes a `Refused` whose `isRepeat()` is true and whose `duplicate` is false), then `ProcessorResult.alreadyApplied`, `CommandDispatch.Refused.alreadyApplied` with `isRepeat()`, and `CommandRegistrations.filled` (AC-4, AC-5)
  - files: oms-core/src/main/java/org/example/oms/service/ProcessorResult.java, oms-core/src/main/java/org/example/oms/service/command/CommandDispatch.java, oms-core/src/main/java/org/example/oms/service/command/CommandRegistrations.java, oms-core/src/main/java/org/example/oms/service/execution/ExecutionCommandProcessor.java, oms-core/src/test/java/org/example/oms/service/command/CommandDispatcherTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.command.*' --tests 'org.example.oms.api.CommandControllerWebMvcTest'` passes
- [x] **T-4** Throw for a kept refusal in the listener: failing `CommandListenerTest#refusalIsKeptExactlyForVenueFacts` and `#repeatOfAKeptTypeIsAcknowledged` first, then `VenueFactRefusedException` and the branch in `CommandListener.handle` (counts `refused`, not `failed`); change `#refusedLifecycleCommand_isAcknowledged` and `#eachRegisteredType_isMappedWithItsHeaderAndCounted` to a final type or a repeat (AC-3, AC-4, AC-7)
  - files: oms-core/src/main/java/org/example/oms/config/VenueFactRefusedException.java, oms-core/src/main/java/org/example/oms/config/CommandListener.java, oms-core/src/test/java/org/example/oms/config/CommandListenerTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.config.CommandListenerTest'` passes
- [x] **T-5** Dead-letter a kept refusal without a retry and with one WARN line: failing `KafkaConsumerConfigTest#keptRefusalIsNotRetried` first, then `CommandBackOffs.keptRefusal`, the third argument of `backOffFor`, and the back-off and destination functions of `commandErrorHandler` (AC-3, AC-9)
  - files: oms-core/src/main/java/org/example/oms/config/CommandBackOffs.java, oms-core/src/main/java/org/example/oms/config/KafkaConsumerConfig.java, oms-core/src/test/java/org/example/oms/config/KafkaConsumerConfigTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.config.*'` passes
- [x] **T-6** Prove the two cases of R-5 end to end: new `VenueFactRefusalIntegrationTest` with `fillOnAnExpiredOrderIsDeadLetteredAtOnce` (record, reason, no change, one REFUSED row, sentinel applied, counters), `overfillIsDeadLettered` and `oneWarnLineAndNoError` (AC-1, AC-2, AC-7, AC-9)
  - files: oms-core/src/test/java/org/example/oms/integration/VenueFactRefusalIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.VenueFactRefusalIntegrationTest'` passes
- [x] **T-7** Prove repeats and REST: add `repeatsAreAcknowledged` and `restRefusalIsAnsweredAndNotDeadLettered` (AC-4, AC-5)
  - files: oms-core/src/test/java/org/example/oms/integration/VenueFactRefusalIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.VenueFactRefusalIntegrationTest'` passes
- [x] **T-8** Prove the redrive: add `redriveAppliesOnceTheCauseIsGone` and `redriveWhileStillRefusedIsDeadLetteredAgain` (AC-6)
  - files: oms-core/src/test/java/org/example/oms/integration/VenueFactRefusalIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.VenueFactRefusalIntegrationTest'` passes
- [x] **T-9** Move `CommandLogKafkaIntegrationTest#refusedKafkaCommandIsAcknowledgedAndLogged` to a final type, and run the integration classes that send venue commands over Kafka or assert refusals (AC-3, AC-4)
  - files: oms-core/src/test/java/org/example/oms/integration/CommandLogKafkaIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.CommandLogKafkaIntegrationTest' --tests 'org.example.oms.integration.CommandErrorPolicyIntegrationTest' --tests 'org.example.oms.integration.CommandRedriveIntegrationTest' --tests 'org.example.oms.integration.DuplicateCommandIntegrationTest' --tests 'org.example.oms.integration.CommandListenerKafkaIntegrationTest' --tests 'org.example.oms.integration.ExecutionLifecycleKafkaIntegrationTest'` passes
- [x] **T-10** Show that `oms-dead-letters` fires on a refused venue fact: new case in `rule-tests.yml` with a growing `kafka_dead_letters{exception="VenueFactRefusedException"}` series of oms-core (AC-8)
  - files: oms-core/src/test/resources/alerting/rule-tests.yml
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.AlertRuleEvaluationTest'` passes
- [x] **T-11** Update the knowledge base: Kafka pattern (rule 4, the final-or-kept table, stable ids from venue adapters), exception handling (Kafka outcome table), observability (runbook `oms-dead-letters`), execution reporting and task orchestrator where they list the fill pipeline, and `log.md` (R-5 closed) (AC-1, AC-3, AC-4)
  - files: oms-knowledge-base/architecture/patterns/kafka-messaging.md, oms-knowledge-base/framework/exception-handling.md, oms-knowledge-base/infrastructure/observability.md, oms-knowledge-base/domain/concepts/execution-reporting.md, oms-knowledge-base/framework/task-orchestrator.md, oms-knowledge-base/log.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base`, `node tools/okf-check/check-kb-refs.mjs .` and `node tools/docs-check/docs-check.mjs --root .` report no errors
- [x] **T-13** Prove a refused lifecycle fact end to end: add `refusedLifecycleFactsOfTheVenueAreDeadLettered` (accept, reject, cancel, cancel reject, replace on an expired order), and measure "no back-off" in `fillOnAnExpiredOrderIsDeadLetteredAtOnce` by the listener's receipt times (AC-1, AC-3)
  - files: oms-core/src/test/java/org/example/oms/integration/VenueFactRefusalIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.VenueFactRefusalIntegrationTest'` passes
- [x] **T-14** Bring the two tests the full check found up to the new behaviour: the stale fill of `ExpectedVersionIntegrationTest#staleVersionIsRefusedOverKafka` is kept (one dead letter), and `PipelineTracingIntegrationTest` lists `DeduplicateExecutionTask` (AC-3, AC-4)
  - files: oms-core/src/test/java/org/example/oms/integration/ExpectedVersionIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/PipelineTracingIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.ExpectedVersionIntegrationTest' --tests 'org.example.oms.integration.PipelineTracingIntegrationTest'` passes
- [x] **T-15** Correct the knowledge base pages that still described the old behaviour (list in design.md, Knowledge Base Updates), the simulator's ids in the Kafka pattern, and the runbook (alert is per topic; a redriven fact is judged against the order as it is now) (AC-3, AC-4)
  - files: oms-knowledge-base/capabilities/execution-processing.md, oms-knowledge-base/architecture/concepts/target-architecture.md, oms-knowledge-base/architecture/patterns/kafka-messaging.md, oms-knowledge-base/infrastructure/observability.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base`, `node tools/okf-check/check-kb-refs.mjs .` and `node tools/docs-check/docs-check.mjs --root .` report no errors
- [x] **T-12** Run spec verify (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-9)
  - verify: `node specs/tools/spec.mjs verify SPEC-0135` exits 0

## Notes

- T-6 to T-8 come after the wiring (T-4, T-5): the integration tests need the whole path. The unit
  tests of T-1 to T-5 are the failing tests written first.
- T-13 to T-15 were added on 2026-12-17 after the first full `check` (two failing tests that pinned
  the old behaviour, T-14) and the independent review (no end-to-end proof for a lifecycle fact,
  T-13; knowledge base pages left with the old behaviour, T-15). T-12 stays last.
- T-10 changes no rule: the rule already fires on any growth of the counter; the case pins that
  for the new `exception` value.
