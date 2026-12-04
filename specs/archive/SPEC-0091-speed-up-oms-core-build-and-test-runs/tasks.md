# Tasks — SPEC-0091: Speed up oms-core build and test runs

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

- [x] **T-1** Write `TestTierGuardTest` first (failing), then `TestTierGuard` (`needsDocker(Class)` plus a `BeforeAllCallback` active only when `oms.test.tier=unit`) and its `META-INF/services` registration (AC-1)
  - files: oms-core/src/test/java/org/example/oms/testsupport/TestTierGuard.java, oms-core/src/test/java/org/example/oms/testsupport/TestTierGuardTest.java, oms-core/src/test/resources/META-INF/services/org.junit.jupiter.api.extension.Extension
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.testsupport.TestTierGuardTest'` passes (before the split, with the plain `test` task)
- [x] **T-2** Tag every Docker-needing class `@Tag("integration")`: `AbstractKafkaPostgresIntegrationTest` (inherited by all subclasses), every `@Testcontainers` class, `LeadershipTest`, `OtlpExportIntegrationTest`, and any other class the guard flags (AC-1, AC-2)
  - files: oms-core/src/test/java/org/example/oms/integration/*.java, oms-core/src/test/java/org/example/oms/replay/ReplayHarnessIntegrationTest.java, oms-core/src/test/java/org/example/oms/**/LeadershipTest.java, AvroPayloadCodecTest.java
  - verify: a scan over the test sources (the plan's classification script) lists 88 Docker-needing test classes and every one is tagged directly or through its base
- [x] **T-3** Write `TestSplitCanaryTest` (tagged integration, always fails), then split oms-core's tests in `build.gradle`: shared `withType(Test)` config, `test` excluding the tag with the guard on, `integrationTest` including it and excluding the canary unless `-PtestSplitCanary`, `check` depending on both (AC-1, AC-2, AC-3)
  - files: oms-core/build.gradle, oms-core/src/test/java/org/example/oms/testsupport/TestSplitCanaryTest.java
  - verify: `cd oms-core && ./gradlew test --rerun` passes with the guard on (no class flagged), and `./gradlew check --dry-run` lists `:integrationTest`
- [x] **T-4** Root aggregates: `buildAll` → `assemble` + `test` of every included build, new `checkAll` → `check`, root `check` → `checkAll` (AC-4)
  - files: build.gradle
  - verify: `./gradlew buildAll --dry-run` lists `:oms-core:test` and not `:oms-core:integrationTest`; `./gradlew checkAll --dry-run` lists `:oms-core:integrationTest`
- [x] **T-5** Write the AC scripts: `test-split-check.ps1` (steps unit-no-docker, canary, aggregates) and `test-split-report.mjs` (baseline coverage, slow-test sum, task wall times) (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7)
  - files: oms-core/scripts/test-split-check.ps1, oms-core/scripts/test-split-report.mjs
  - verify: `powershell -File oms-core/scripts/test-split-check.ps1` exits 0; `node oms-core/scripts/test-split-report.mjs --help` prints its usage
- [x] **T-6** `DeadLetterReader`: package-private constructor taking the deadline (public one passes `DEADLINE`, request timeouts capped at the deadline); `DeadLetterReaderTest#unreachableBrokerFailsWithinTheBound` uses 1 s and asserts failure within 3 s (AC-6)
  - files: oms-core/src/main/java/org/example/oms/admin/DeadLetterReader.java, oms-core/src/test/java/org/example/oms/admin/DeadLetterReaderTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.admin.DeadLetterReaderTest'` passes and the method takes under 4 s in its XML result
- [x] **T-7** `TestWindows` (`SETTLE` 500 ms, `QUIET` 1 s, with R1–R3 in its Javadoc); R1 and R2 in `CommandErrorPolicyIntegrationTest` (`deadLetters(key, expected, deadline)` stops at the expected count plus `SETTLE`; negative windows → `QUIET`) (AC-6)
  - files: oms-core/src/test/java/org/example/oms/integration/TestWindows.java, oms-core/src/test/java/org/example/oms/integration/CommandErrorPolicyIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.CommandErrorPolicyIntegrationTest'` passes
- [x] **T-8** R1 and R2 in the outbox tests: `OutboxHoldIntegrationTest` (positive `ordersMessages` returns at the first match, negative → `QUIET`), `OutboxDeadLetterIntegrationTest` (positive `ordersMessages` + `hasSize(1)` → R1, negatives → `QUIET`), `PointerOutboxIntegrationTest` (negative → `QUIET`) (AC-6)
  - files: oms-core/src/test/java/org/example/oms/integration/OutboxHoldIntegrationTest.java, OutboxDeadLetterIntegrationTest.java, PointerOutboxIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests '*OutboxHold*' --tests '*OutboxDeadLetterIntegrationTest' --tests '*PointerOutboxIntegrationTest'` passes
- [x] **T-9** R2 in the dead-letter count helpers: `OrderVersionIntegrationTest`, `ExpectedVersionIntegrationTest`, `ExecutionLifecycleKafkaIntegrationTest`, `CommandRetryBudgetIntegrationTest` (3 s / 2 s negative windows → `QUIET`; windows that watch something slower keep their length, noted below) (AC-6)
  - files: oms-core/src/test/java/org/example/oms/integration/OrderVersionIntegrationTest.java, ExpectedVersionIntegrationTest.java, ExecutionLifecycleKafkaIntegrationTest.java, CommandRetryBudgetIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests '*OrderVersion*' --tests '*ExpectedVersionIntegrationTest' --tests '*ExecutionLifecycleKafkaIntegrationTest' --tests '*CommandRetryBudgetIntegrationTest'` passes
- [x] **T-10** R3 and R4 in `TwoInstanceIntegrationTest`: GTD due `now + 2 s`; the 1.5 s "further polls" sleeps → `QUIET` (AC-6)
  - files: oms-core/src/test/java/org/example/oms/integration/TwoInstanceIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.TwoInstanceIntegrationTest'` passes
- [x] **T-11** Documentation: `delivery/testing.md` (test tasks, the integration tag, the guard, `TestWindows` rules), `CLAUDE.md` (Common Commands, Testing), `oms-core/README.md`, `specs/project.md` (Tests) (no AC)
  - files: oms-knowledge-base/delivery/testing.md, CLAUDE.md, oms-core/README.md, specs/project.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports no errors, and each file names `integrationTest` and `checkAll`
- [x] **T-12** Full run and measurement: `cd oms-core && ./gradlew check --rerun-tasks`, then `node oms-core/scripts/test-split-report.mjs --baseline specs/changes/SPEC-0091-speed-up-oms-core-build-and-test-runs/baseline-2026-12-03-tests.tsv --slow-limit 240 --it-limit 750` (AC-2, AC-5, AC-6, AC-7)
  - files: none
  - verify: the build passes and the report exits 0 (every baseline method once, no failure or skip, `test` < 180 s, slow sum ≤ 240 s, `integrationTest` ≤ 750 s, `--it-limit 750`)
- [x] **T-13** Run spec verify (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7)
  - files: none
  - verify: `node specs/tools/spec.mjs verify SPEC-0091` exits 0

## Notes

- T-1 before T-3: the guard must exist before the split, so the first unit-only run flags any class T-2 missed.
- T-6 to T-10 can run in any order; each changes test-side waits only (production: T-6's constructor).
- T-12 needs a quiet machine (no other Gradle run in oms-core): timings are compared with the baseline.
