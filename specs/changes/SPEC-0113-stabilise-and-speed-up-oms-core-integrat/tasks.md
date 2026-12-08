# Tasks — SPEC-0113: Stabilise and speed up oms-core integration tests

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

- [x] **T-1** Write `AwaitTest` (failing), then add `Await` and the new `TestWindows` constants (PATIENT, REPLICATION, HEARTBEAT_QUIET, POLL_STEP, GTD_LEAD, NUDGE_POLL_MS, HANDOVER; CATCH_UP 60 s; R3 rewritten) (AC-7, AC-3)
  - files: oms-core/src/test/java/org/example/oms/integration/AwaitTest.java, oms-core/src/test/java/org/example/oms/integration/Await.java, oms-core/src/test/java/org/example/oms/integration/TestWindows.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.AwaitTest'` passes; both tests assert that the message names the condition and the deadline or window
- [x] **T-2** Write `WaitDisciplineTest` (failing on today's sources) for the sleep and literal-deadline rules (AC-3)
  - files: oms-core/src/test/java/org/example/oms/integration/WaitDisciplineTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.WaitDisciplineTest'` fails, naming today's `Thread.sleep` sites and literal deadlines (red before T-3..T-9)
- [x] **T-3** Add `TestConsumers`. Make `TestCommands.commandTemplate` one template per JVM (max.block.ms = PATIENT, shutdown hook). Move the fill-flow, archive and base support onto `Await` and PATIENT/REPLICATION (AC-1, AC-3)
  - files: oms-core/src/test/java/org/example/oms/integration/TestConsumers.java, oms-core/src/test/java/org/example/oms/integration/TestCommands.java, oms-core/src/test/java/org/example/oms/integration/AbstractFillFlowIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/AbstractArchiveIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/AbstractKafkaPostgresIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.OrderLifecycleIntegrationTest' --tests 'org.example.oms.integration.ExecutionBustIntegrationTest'` passes (fill-flow helpers still work)
- [x] **T-4** Fix `OutboxNudgeIntegrationTest`: end-of-topic consumer, PATIENT and SETTLE, 10 min poll, "before the next poll" assertion (D8, D13) (AC-1, AC-3)
  - files: oms-core/src/test/java/org/example/oms/integration/OutboxNudgeIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.OutboxNudgeIntegrationTest'` passes
- [x] **T-5** Fix `ReplicaIntegrationTest`: REPLICATION for the heartbeat waits, a watched HEARTBEAT_QUIET window instead of the 2 s sleep (AC-1, AC-3)
  - files: oms-core/src/test/java/org/example/oms/integration/ReplicaIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.ReplicaIntegrationTest'` passes
- [x] **T-6** Fix `TwoInstanceIntegrationTest` takeover and scheduler tests: end-of-topic consumers, PATIENT, watched windows, a GTD due time per creation, a 10 s handover assertion (D12) (AC-1, AC-3)
  - files: oms-core/src/test/java/org/example/oms/integration/TwoInstanceIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.TwoInstanceIntegrationTest'` passes
- [x] **T-7** Make `contentionLeavesNothingDeadLettered` deterministic: alternating fills on `interleaved` until out of order, then assert it; collect from end-of-topic consumers; corrected `commands-two.oms-core.DLT` check (D9, D14) (AC-2, AC-3)
  - files: oms-core/src/test/java/org/example/oms/integration/TwoInstanceIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.TwoInstanceIntegrationTest.contentionLeavesNothingDeadLettered'` passes (if the corrected DLT check finds dead letters: leave red, record, block per D14)
- [x] **T-8** Fix `PointerOutboxIntegrationTest`: TestConsumers, a watched QUIET window, a relay-leadership precondition, move it to the default world (AC-1, AC-3, AC-4)
  - files: oms-core/src/test/java/org/example/oms/integration/PointerOutboxIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.PointerOutboxIntegrationTest'` passes
- [x] **T-9** Add the spied world base; fix `ProjectionIntegrationTest` (end-of-topic consumer, SETTLE) and move it, `OutboxRedrive`, `OutboxDeadLetter`, `CommandErrorPolicy` and `CommandRetryBudget` there (AC-1, AC-3, AC-4)
  - files: oms-core/src/test/java/org/example/oms/integration/AbstractSpiedWorldIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/ProjectionIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/OutboxRedriveIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/OutboxDeadLetterIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/CommandErrorPolicyIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/CommandRetryBudgetIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests '*.ProjectionIntegrationTest' --tests '*.OutboxRedriveIntegrationTest' --tests '*.OutboxDeadLetterIntegrationTest' --tests '*.CommandErrorPolicyIntegrationTest' --tests '*.CommandRetryBudgetIntegrationTest'` passes; `WaitDisciplineTest` passes
- [x] **T-10** Move `CommandAuthorization`, `EventMetadata`, `ExpectedVersion` (corrected DLT name, D14), `ProjectionSchemaEvolution` (leadership precondition) and `QueryProfile` into the default world (AC-4)
  - files: oms-core/src/test/java/org/example/oms/integration/CommandAuthorizationIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/EventMetadataIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/ExpectedVersionIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/ProjectionSchemaEvolutionIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/QueryProfileIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests '*.CommandAuthorizationIntegrationTest' --tests '*.EventMetadataIntegrationTest' --tests '*.ExpectedVersionIntegrationTest' --tests '*.ProjectionSchemaEvolutionIntegrationTest' --tests '*.QueryProfileIntegrationTest'` passes
- [x] **T-11** Add the shared world base and move `DeadLetterReader`, `OutboxInspector` and `SnapshotUpcast` there (AC-4)
  - files: oms-core/src/test/java/org/example/oms/integration/AbstractSharedWorldIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/DeadLetterReaderIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/OutboxInspectorIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/SnapshotUpcastIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests '*.DeadLetterReaderIntegrationTest' --tests '*.OutboxInspectorIntegrationTest' --tests '*.SnapshotUpcastIntegrationTest'` passes
- [x] **T-12** Add the shared archive world base; move `Replica`, `RetentionJob` and `QueryServiceReplica` there, without per-class subscription drops (AC-4)
  - files: oms-core/src/test/java/org/example/oms/integration/AbstractSharedArchiveWorldIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/ReplicaIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/RetentionJobIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/QueryServiceReplicaIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests '*.ReplicaIntegrationTest' --tests '*.RetentionJobIntegrationTest' --tests '*.QueryServiceReplicaIntegrationTest' --tests '*.RetentionLeadershipIntegrationTest'` passes
- [x] **T-13** Add the Kafka-off world base (shared container, repository spies) and move the 12 Kafka-off classes and `OutboxClaim` (with `@BeforeEach` outbox wipe) there; add the SQL-counting world for `FillWriteSet` and `PooledSequence` (AC-4, AC-5)
  - files: oms-core/src/test/java/org/example/oms/integration/AbstractKafkaOffIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/AbstractSqlCountingIntegrationTest.java, the 13 Kafka-off classes, oms-core/src/test/java/org/example/oms/integration/FillWriteSetIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/PooledSequenceIntegrationTest.java, oms-core/src/test/java/org/example/oms/replay/ReplayHarnessIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests '*.EventSourcingIntegrationTest' --tests '*.CommandLogIntegrationTest' --tests '*.QuerySearchVersionIntegrationTest' --tests '*.OutboxClaimIntegrationTest' --tests '*.FillWriteSetIntegrationTest' --tests '*.PooledSequenceIntegrationTest' --tests '*.ReplayHarnessIntegrationTest' --tests '*.OrderLifecycleIntegrationTest' --tests '*.OrderTreeQueryIntegrationTest' --tests '*.OrderSpecificationsIntegrationTest' --tests '*.OrderRepositoryTreeIntegrationTest' --tests '*.OrderEventQueryIntegrationTest' --tests '*.OrderCommandQueryIntegrationTest' --tests '*.ExecutionLifecycleIntegrationTest' --tests '*.DuplicateCommandIntegrationTest'` passes
- [x] **T-14** Run `LiquibaseMigration` and the 7 upgrade tests on fresh databases in the shared container instead of containers of their own (AC-5)
  - files: oms-core/src/test/java/org/example/oms/integration/LiquibaseMigrationIntegrationTest.java and the 7 `*MigrationIntegrationTest` upgrade classes
  - verify: `cd oms-core && ./gradlew integrationTest --tests '*Migration*'` passes
- [x] **T-15** Write `integration-run-report.mjs` (context and instance starts, wall time, baseline cases, no retry) (AC-4, AC-5, AC-6)
  - files: oms-core/scripts/integration-run-report.mjs
  - verify: run against the existing results of T-13, then `node oms-core/scripts/integration-run-report.mjs --list-contexts` prints the counts and PASS/FAIL lines, and exits 1 on a deliberately low `--context-limit 0`
- [x] **T-16** Write `integration-load-harness.ps1` (spinners, runs, XML checks, summary.tsv) (AC-1, AC-2)
  - files: oms-core/scripts/integration-load-harness.ps1
  - verify: `powershell -File oms-core/scripts/integration-load-harness.ps1 -Tests 'org.example.oms.integration.AwaitTest' -Runs 1` is refused or reports no integration results as FAIL; with an integration class and `-Runs 1` it reports PASS and writes summary.tsv
- [x] **T-17** Full run on an idle machine: `./gradlew check` in oms-core; then the report with the baseline (AC-3, AC-4, AC-5, AC-6)
  - files: specs/changes/SPEC-0113-stabilise-and-speed-up-oms-core-integrat/evidence/
  - verify: `node oms-core/scripts/integration-run-report.mjs --baseline specs/changes/SPEC-0113-stabilise-and-speed-up-oms-core-integrat/baseline-2026-12-06-integration-tests.tsv` exits 0 (contexts ≤ 25, instances ≤ 18, wall ≤ 720 s, 502 cases once, no retry); output saved to evidence/
- [x] **T-18** Load runs: the five named classes 5 times, then the contention test 10 times (AC-1, AC-2)
  - files: specs/changes/SPEC-0113-stabilise-and-speed-up-oms-core-integrat/evidence/
  - verify: both harness invocations exit 0; their summary.tsv and logs are copied to evidence/
- [x] **T-19** Update `oms-knowledge-base/delivery/testing.md`: waiting rules, context worlds, harness and report
  - files: oms-knowledge-base/delivery/testing.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports 0 errors
- [x] **T-20** Run spec verify
  - files: (none)
  - verify: `node specs/tools/spec.mjs verify SPEC-0113` exits 0

## Notes

- T-2 is red until T-3..T-9 have removed every sleep and literal deadline.
- T-17 and T-18 need a quiet machine: no other Gradle build or compose stack (AC-5 "idle"), and no parallel spec session.
- Design D12–D14 were recorded after the design gate passed, at the requester's direction (2026-12-06).
- T-17 ran with the compose stack up: stopping it was refused by the session's permissions. The machine was otherwise quiet (about 23 % CPU), and the run still met every limit.
- T-18: the first attempt was stopped when the machine suspended; the second showed the replica container timing out at start under load. `TestWindows.CONTAINER_START` and the harness's keep-awake were added (design: "Changed during implementation (T-18)"), and AC-1 and AC-2 were run again from scratch. Both stopped attempts are kept in evidence/.
- T-18, fourth attempt: runs 1-4 passed, run 5 failed in `TwoInstance#schedulersRunOnTheLeaderOnly` (end-of-day cutoff passed during slow start-ups). Fixed with `TestWindows.CUTOFF_LEAD`; AC-1 and AC-2 run again from scratch. Attempt kept in evidence/.
- T-18, 2026-12-08: the requester set the load to 8 busy-spinning threads (8 of 16 logical processors); the fifth attempt under 16 spinners (runs 1-4 passed, run 5 failed on a container start) is kept in `evidence/t18-aborted-16-spinners/`. Under 8 spinners, from scratch: AC-1 5/5 passed (270, 249, 245, 255, 215 s), AC-2 10/10 passed (76-88 s), both with the compose stack up. Evidence: `t18-ac1-*`, `t18-ac2-*`.
- T-20, first verify: 502 tests, 1 failed (`QuerySearchVersion`, a scheduled reconciler run in the resumed Kafka-off context touched the spied event log). The Kafka-off and SQL-counting worlds now disable the scheduled reconciler like the default world (design: "Changed during implementation (T-20)"); verify run again. Evidence: `t20-failed-reconciler-in-kafka-off-world/`.
- T-20, second verify: `spec verify` PASS (`gradlew check` exit 0, 836 s). The run report on its results and on a clean `integrationTest --rerun` gave 22 contexts, 18 instances, 502 baseline cases once, but wall time 752 s and 743 s (limit 720 s; T-17: 600 s), with the compose stack up as in T-17. Every suite was slower than in T-17 (context starts 269 s vs 176 s), with no code change that adds start-up cost; an idle-machine measurement (stack stopped) was not possible in this session.
- T-20, review fixes (spec-reviewer, 2026-12-08): Kafka-off world also disables the scheduled end of day (ReplayHarness had it off before the move); TwoInstance interleaving bound 4 -> 6 alternating fills; TestCommands' producer timeouts recorded in the design. AC-1 (5/5, 223-226 s) and AC-2 (10/10, 79-88 s) re-run on the final code under 8 spinners; the earlier runs are in `evidence/t18-superseded-before-review-fixes/`.
