# Design — SPEC-0091: Speed up oms-core build and test runs

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

**Build.** The root `build.gradle` aggregates the included builds: `buildAll` depends on `:build`
of all six (`oms-contracts`, `oms-core`, `oms-streaming-service`, `oms-exchange-simulator`,
`oms-ui`, `oms-price-service`), `testAll` on `:test`, and root `build` on `buildAll`. In
`oms-core/build.gradle` one `test` task (`useJUnitPlatform()`, `maxHeapSize = '2g'`, a sanitised
Windows `Path`) runs all 163 test classes in one JVM. Spec verify runs `./gradlew check` per module
(`specs/config.json`); CI (`.github/workflows/spec-gates.yml`) runs `spec ci`, which uses the same
commands.

**Which tests need Docker.** 88 of the 163 classes start Testcontainers Postgres or Kafka:
- everything extending `AbstractKafkaPostgresIntegrationTest`
  (`oms-core/src/test/java/org/example/oms/integration/`), directly or through
  `AbstractFillFlowIntegrationTest`, `AbstractOrderTreeIntegrationTest` or
  `AbstractArchiveIntegrationTest`, including subclasses of concrete tests
  (`OutboxHoldTwoInstanceIntegrationTest`, `OrderVersionTwoInstanceIntegrationTest`);
- classes with their own `@Testcontainers` / `@Container` (`LiquibaseMigrationIntegrationTest`, the
  `*MigrationIntegrationTest` classes, `AvroPayloadCodecTest`, …) or a static container
  (`LeadershipTest`);
- `OtlpExportIntegrationTest`, a full `@SpringBootTest` that calls
  `AbstractKafkaPostgresIntegrationTest.registerCommonProperties`, which starts the shared
  containers.

The other 75 classes are plain JUnit/Mockito tests and Spring slices (`@WebMvcTest`) with no
container. In the 2026-12-03 baseline they account for 646 of 1026 test cases and about 65 s.

**Where the waiting is.** The 50 tests of 2 s or more (`baseline-2026-12-03-tests.tsv`) wait in
four ways:
1. *Positive lookups that read a whole window.* `CommandErrorPolicyIntegrationTest.deadLetters(key,
   wait)` polls the DLT until the deadline even after the expected record has arrived, so
   `retryableFailurePastWindowDeadLettered` always spends 15 + 3 = 18 s and
   `nonRetryableFailureDeadLetteredAtOnce` 15 s. `OutboxHoldIntegrationTest.ordersMessages(other,
   10 s)` (used by its subclass too) and `OutboxDeadLetterIntegrationTest.ordersMessages(orderId, 3 s)`
   do the same. `OutboxDeadLetterIntegrationTest.deadLetters` already does it well: it stops at the
   first match, then reads 500 ms more to catch a duplicate. That is the closest example.
2. *A production deadline in a unit test.* `DeadLetterReaderTest.unreachableBrokerFailsWithinTheBound`
   waits twice for `DeadLetterReader.DEADLINE` (8 s, a constant) against `127.0.0.1:1`.
3. *Negative windows* ("nothing is dead-lettered", "the held row is not published"): 2–3 s each, in
   `CommandErrorPolicy`, `OutboxDeadLetter`, `OutboxHold`, `PointerOutbox`, `OrderVersion`,
   `ExpectedVersion`, `ExecutionLifecycleKafka` and `CommandRetryBudget` tests. What they watch
   polls far faster: the outbox relay every 200 ms (`kafka.outbox.poll-interval-ms`), the consumer
   retry back-off at most 0.5 s and the concurrency back-off at most 0.5 s in tests
   (`registerCommonProperties`).
4. *Real work*: `TwoInstanceIntegrationTest` starts two extra Spring instances per test (about 5 s
   each), replay, migration rollbacks, concurrent fills. Out of scope (context reuse).

Read: `oms-knowledge-base/delivery/testing.md`, `specs/project.md`, the classes above,
`oms-core/src/main/resources/application.yml` (`kafka.error-policy`, `kafka.outbox`,
`kafka.consumer`).

## Approach

### 1. Two test tasks in oms-core (What Changes 1–2)

- A JUnit 5 tag, **`integration`**, marks every Docker-needing class:
  - `@Tag("integration")` on `AbstractKafkaPostgresIntegrationTest`. `@Tag` is `@Inherited`, so
    every subclass, at any depth, carries it.
  - `@Tag("integration")` on each class that needs Docker without that base:
    `LiquibaseMigrationIntegrationTest`, every other class with `@Testcontainers` (the plan lists
    them from `grep -l @Testcontainers`), `LeadershipTest`, `OtlpExportIntegrationTest`.
- `oms-core/build.gradle`:
  ```groovy
  tasks.withType(Test).configureEach {          // shared: JUnit, heap, Windows Path
      maxHeapSize = '2g'
      if (runningOnWindows) { … as today … }
  }
  tasks.named('test') {
      description = 'Runs the unit tests: no Docker, no Testcontainers.'
      useJUnitPlatform { excludeTags 'integration' }
      systemProperty 'junit.jupiter.extensions.autodetection.enabled', 'true'
      systemProperty 'oms.test.tier', 'unit'
  }
  def integrationTest = tasks.register('integrationTest', Test) {
      description = 'Runs the integration tests (Testcontainers Postgres and Kafka).'
      group = 'verification'
      testClassesDirs = sourceSets.test.output.classesDirs
      classpath = sourceSets.test.runtimeClasspath
      useJUnitPlatform { includeTags 'integration' }
      shouldRunAfter tasks.named('test')
      if (!project.hasProperty('testSplitCanary')) { exclude '**/TestSplitCanaryTest*' }
  }
  tasks.named('check') { dependsOn integrationTest }
  ```
  Results land in `build/test-results/test/` and `build/test-results/integrationTest/`.
- **Guard, `TestTierGuard`** (`oms-core/src/test/java/org/example/oms/testsupport/TestTierGuard.java`),
  a JUnit `BeforeAllCallback` registered through
  `src/test/resources/META-INF/services/org.junit.jupiter.api.extension.Extension`. It is active only
  when `oms.test.tier=unit` (the `test` task), and the autodetection property is set only there. It
  fails a test class that looks like it needs Docker:
  `@Testcontainers` on it or a superclass, a field whose type is a Testcontainers
  `GenericContainer` (since verification: any `Startable`, static or not; see the notes under
  Alternatives & Decisions), or `@SpringBootTest` loading `OmsApplication` (a full context always needs
  Postgres). The message names the class and says to tag it `@Tag("integration")`. A future untagged
  Testcontainers class therefore fails `test` at once instead of quietly slowing it down. The rule is
  a static method, `TestTierGuard.needsDocker(Class<?>)`, unit tested directly.
- **Canary for AC-3**, `TestSplitCanaryTest` (in `testsupport`, tagged `integration`): one test that
  always fails. `integrationTest` excludes it unless `-PtestSplitCanary` is given, so normal runs
  never see it, neither as a failure nor as a skip.

### 2. Root aggregate tasks (What Changes 3)

```groovy
tasks.register('buildAll') {
    group = 'build'
    description = 'Compiles, packages and runs the unit tests of every included build (no oms-core integration tests).'
    dependsOn includedTaskRefs(':assemble')
    dependsOn includedTaskRefs(':test')
}
tasks.register('checkAll') {
    group = 'verification'
    description = 'Runs check in every included build: all tests, oms-core integration tests included.'
    dependsOn includedTaskRefs(':check')
}
```
`testAll`, `cleanAll`, `bootJarAll` and root `build` → `buildAll` stay as they are. Inside a module,
`./gradlew build` keeps Gradle's meaning (assemble + check), so it still runs everything; only the
root aggregate is quick.

### 3. Shorter waits (What Changes 4)

Rules, applied to every test in the baseline list:

- **R1 — a positive lookup returns when it has what it expects.** A lookup that the test expects to
  find `n` records stops as soon as it has `n`, then reads for `SETTLE` (500 ms) more, so a duplicate
  still shows up in the size assertion. It still fails if fewer than `n` arrive by the deadline. The
  deadline stays the same (it is an upper bound, not a wait). The pattern is the existing
  `OutboxDeadLetterIntegrationTest.deadLetters`.
- **R2 — a negative window is at least twice the slowest interval it watches**, and no longer:
  `QUIET` = 1 s, which is ≥ 2 × 0.5 s (consumer and concurrency back-off caps in tests) and 5 × the
  200 ms relay poll. Windows of 2–3 s become `QUIET`. A window that watches something slower keeps
  its length, and the plan notes why.
- **R3 — a fixed sleep follows R2.** "A few more polls" sleeps become `QUIET`; a sleep longer than
  `QUIET` whose reason is a slower mechanism stays (e.g. `OutboxHoldIntegrationTest#oldestAgeGaugeReportsTheHeldRow`'s
  1.1 s, which lets the held row's age pass the 1 s the test asserts).
- **R4 — test-side scheduling only.** Timing set by the test itself (a GTD order due `now + 5 s`
  with a 500 ms poll) is cut to the least that keeps the order valid at creation (`now + 2 s`).
- `SETTLE` and `QUIET` live in one place, `org.example.oms.integration.TestWindows`, with the
  reasoning above in its Javadoc.

Concrete changes, with the 2026-12-03 times:

| Test (baseline s) | Change | Rule | Expected saving |
|---|---|---|---|
| `CommandErrorPolicyIntegrationTest` `retryableFailurePastWindowDeadLettered` (18.5), `nonRetryableFailureDeadLetteredAtOnce` (16.2) | `deadLetters(key, expected, deadline)` stops at `expected` + `SETTLE` | R1 | ~27 s |
| same class: `retryableFailureRetriedThenProcessedOnce` (4.8), `concurrencyConflictNeverDeadLettered` (7.2) | `deadLetters(key, Duration.ofSeconds(2))` → `QUIET`; `sleep(1_000)` → `QUIET` already 1 s, unchanged | R2 | ~2 s |
| `DeadLetterReaderTest#unreachableBrokerFailsWithinTheBound` (16.8) | a package-private constructor `DeadLetterReader(bootstrap, registry, enabled, Duration deadline)`; the public one passes `DEADLINE` (8 s). The test uses 1 s and asserts failure within 3 s | — | ~14 s |
| `OutboxHoldIntegrationTest#rowsBehindAStuckRowAreHeld` (12.5) and `OutboxHoldTwoInstanceIntegrationTest` (14.8) | `ordersMessages(other, 10 s)` with `anyMatch(eventId 1)` → returns at the first match; negative `ordersMessages(held, 2 s)` → `QUIET` | R1, R2 | ~19 s |
| `OutboxDeadLetterIntegrationTest` `transientOutageNeverDeadLettered` (10.4), `retryableFailureThenSuccessDeliveredOnce` (6.2), `nonRetryableSendDeadLetteredAndAggregateHeld` (4.1) | positive `ordersMessages(…, 3 s)` + `hasSize(1)` → R1; negative `deadLetters(…, 2 s)` and `ordersMessages(…, 2 s)` → `QUIET` | R1, R2 | ~7 s |
| `TwoInstanceIntegrationTest#schedulersRunOnTheLeaderOnly` (17.6), `reconcilerRunsOnTheLeaderOnly` (12.9) | GTD due `now + 5 s` → `now + 2 s`; the 1.5 s "further polls" sleeps → `QUIET` (≥ 2 × the 500 ms and 300 ms schedules) | R4, R3 | ~4 s |
| `OrderVersionIntegrationTest` / `…TwoInstance…` `#kafkaFillRetriedAfterAConflict` (6.5 each) | `deadLetters(key)` 3 s window → `QUIET` | R2 | ~4 s |
| `ExpectedVersionIntegrationTest#staleVersionIsRefusedOverKafka` (3.6), `ExecutionLifecycleKafkaIntegrationTest` (2.9, 2.8) | their 3 s negative DLT windows → `QUIET` | R2 | ~4 s |
| `PointerOutboxIntegrationTest` (6.8), `CommandRetryBudgetIntegrationTest` (6.9) | negative `records(…, 2 s)` → `QUIET`; sleeps already ≤ 1 s unchanged | R2 | ~1 s |

Total about 80 s of the 313 s, against AC-6's limit of 240 s. Every assertion stays; no test is
removed, disabled or renamed (AC-2).

```mermaid
flowchart LR
  buildAll -->|each included build| assemble & test
  checkAll -->|each included build| check
  check --> test
  check --> integrationTest["integrationTest (oms-core)"]
  test -. excludes tag integration .-> unit[(75 classes)]
  integrationTest -. includes tag integration .-> it[(88 classes)]
```

## Contract Changes

None. No OpenAPI or Avro change; this is build and test code only.

## Data & Persistence

None. No entity, changelog or data change.

## Events & Messaging

None. No event, topic or message changes. Tests read the same topics with shorter windows.

## Domain, State & Orchestration

None. No state machine, pipeline or validation change.

## Alternatives & Decisions

- **D1 — Select integration tests by JUnit tag, inherited from the base class.** Alternatives: a
  Gradle filter on class names (`*IntegrationTest`). Rejected: names don't match the need for Docker
  (`LoggingConfigTest`, `TelemetryConfigurationTest`, `LeadershipTest`, `AvroPayloadCodecTest` need
  Docker; nothing named otherwise is guaranteed not to). A separate `integrationTest` source set was
  rejected too: moving 88 files and their shared helpers across source sets is a large churn for the
  same result.
- **D2 — One `integrationTest` task on the `test` source set, with `check` depending on it.**
  Keeps spec verify (`./gradlew check`) and `specs/config.json` unchanged.
- **D3 — The root `buildAll` becomes `assemble` + `test`; a new `checkAll` is the full run; (root `check` unchanged, see below).** Alternative: make oms-core's own `build` skip integration tests. Rejected:
  it changes what `build` means inside a module and would let a module build "succeed" without its
  integration tests. Changing only the root aggregate keeps each module standard (P-18).
- **D4 — `TestTierGuard` extension.** Alternative: no guard. Rejected: a new Testcontainers test
  that forgets the tag would silently run in `test` and drift the quick build back to slow, which is
  the problem this ticket fixes. The guard is one small class plus a services file; no new
  dependency.
- **D5 — The canary is excluded by default instead of `@Disabled` or an assumption.** A disabled or
  assumed-away test shows as skipped in every run; an excluded one doesn't appear at all.
- **D6 — Shorter windows by rule (R1–R4), not by changing production defaults.** The only production
  edit is a package-private constructor on `DeadLetterReader` taking the deadline; the bean and its
  8 s default are unchanged.
- **D7 — AC-1's "no Docker" proof watches Docker's event stream.** `docker events --since <start>
  --until <end> --filter label=org.testcontainers --filter event=create` around a
  `./gradlew test --rerun` run lists every Testcontainers container created, Ryuk included. That is
  more reliable than pointing `DOCKER_HOST` at a dead port: Testcontainers falls back to other
  Docker client strategies (the Windows named pipe), so a broken `DOCKER_HOST` would prove nothing.
- **Changed during implementation — D4's rule covers any container field, static or not.**
  `OrderExecutionProjectionRenameMigrationTest` starts a fresh Postgres per test from an instance
  field in `@BeforeEach`; the first unit-only run created its containers. `needsDocker` now flags a
  field of a Testcontainers type whether static or not, `TestTierGuardTest` asserts it, and the class
  is tagged. Containers created in a local variable are not visible to the guard; AC-1's
  `docker events` check covers them.
- **Changed during implementation — the opt-in load suite stays skipped.**
  `LoadSuiteRunnerTest#runsScriptedFlowAndWritesReport` (SPEC-0047) runs only with
  `OMS_LOAD_SUITE=true` (`@EnabledIfEnvironmentVariable`) and was skipped in the 2026-12-03
  baseline too. It is the one skip the AC-1 and AC-2 checks allow, by name, and the scripts print it.
  It needs no Testcontainers, so it stays in `test`.
- **Changed during implementation — `DeadLetterReader`'s public constructor is `@Autowired`.** With
  a second, package-private constructor Spring no longer picks the only one and failed to create the
  bean ("No default constructor found"); the integration tests caught it. Its timeout messages still
  read in seconds, so the 8 s default reads as before, and `offsets(...)` became an instance method
  because it uses the per-reader deadline.
- **Changed during verification — root `check` does not depend on `checkAll`.** The independent
  review found that the base plugin's `build` depends on `check`, so wiring root `check` →
  `checkAll` made root `build` the full run, against the proposal. Root `check` is left as it was;
  `checkAll` is the full run, and the check script asserts that root `build --dry-run` has no
  `integrationTest`.
- **Changed during verification — the reviewer's wait and guard findings.**
  - A negative window that reads a topic from the start counts from the moment the reader has caught
    up: `TestWindows.QuietWatch` waits until the consumer is assigned and at the end offsets its
    partitions had then, and only then watches for `QUIET`. Otherwise a slow group join or a long
    topic could use up 1 s before the records it watches were read, and the test would pass without
    looking. It fails the test if the reader has not caught up within 30 s. Used by every negative
    DLT and orders-topic lookup in the tables above.
  - `CommandErrorPolicyIntegrationTest#retryableFailurePastWindowDeadLettered` reads on for one more
    retry window (`retry-for`, 3 s) after its dead letter, not `SETTLE`: a second dead letter of the
    same record could only come after another retry window.
  - The guard flags a field of any Testcontainers `Startable` type (a compose container, for
    example), not only `GenericContainer`.
  - `TwoInstanceIntegrationTest#schedulersRunOnTheLeaderOnly` gives its three GTD orders one due
    time, computed once, 3 s ahead rather than 2 s, so slow creations cannot leave too little time.
- **Build changes (P-17):** `oms-core/build.gradle` (`integrationTest` task, `test` filter, shared
  Test config) and the root `build.gradle` (`buildAll`, `checkAll`, `check`). No new plugin or
  dependency.

## Risks & Mitigations

- **A Docker test lands in `test`, or a unit test is lost.** `TestTierGuard` fails the first case.
  `oms-core/scripts/test-split-report.mjs` checks the second: every baseline method runs exactly once
  across both result folders (AC-2).
- **Shorter windows become flaky.** R2 keeps every negative window at least twice the slowest
  interval it watches, and R1 changes no deadline. The full `check` runs twice in verify (once for
  the evidence and once for AC-7's timing); a flaky window fails one of them.
- **A shorter window proves less.** R1 keeps the size assertions and adds a settle read for
  duplicates; R2's windows still cover several cycles of what they watch. The spec-reviewer checks the
  table above against the code.
- **Developers rely on `buildAll` for a full check.** `CLAUDE.md`, the README and `testing.md` name
  `checkAll` and module `check`; spec verify and CI are unchanged.
- **Heap.** Each test JVM keeps `maxHeapSize = '2g'` (SPEC-0067); unit tests need far less, but the
  shared config keeps it simple.

## Test Strategy

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | build (script) | `oms-core/scripts/test-split-check.ps1` step `unit-no-docker` | `./gradlew test --rerun` exits 0, its results have no failure and no skipped test, and `docker events` shows no `org.testcontainers` container created during the run |
| AC-1 | unit | `TestTierGuardTest#needsDocker*` | the guard's rule classifies a `@Testcontainers` class, a static-container class, an `OmsApplication` `@SpringBootTest` and a subclass of a tagged base as Docker-needing, and a plain or `@WebMvcTest` class as not |
| AC-2 | build (script) | `oms-core/scripts/test-split-report.mjs --baseline <tsv>` | after `./gradlew check`, each baseline method appears exactly once across `test-results/test` and `test-results/integrationTest`, none failed or skipped |
| AC-3 | build (script) | `test-split-check.ps1` step `canary`: `./gradlew integrationTest --tests '*TestSplitCanaryTest' check -x test -PtestSplitCanary` (`--tests` is an option of a test task, not of `check`; `check` still runs and fails through its `integrationTest` dependency) | the build exits non-zero and its output contains `Task :integrationTest FAILED` |
| AC-4 | build (script) | `test-split-check.ps1` step `aggregates`: root `./gradlew buildAll --dry-run` and `./gradlew checkAll --dry-run` | `buildAll` lists `:oms-core:test`, `:oms-core:assemble` and the other builds' `:assemble` and `:test`, and not `:oms-core:integrationTest`; `checkAll` lists `:oms-core:integrationTest` |
| AC-5 | build (script) | `test-split-report.mjs` | wall time of `test` (first suite start to last suite end in its XML) < 180 s |
| AC-6 | build (script) | `test-split-report.mjs --baseline <tsv> --slow-limit 240` | the summed time of the 50 baseline methods ≥ 2 s, across both result folders, ≤ 240 s |
| AC-7 | build (script) | `test-split-report.mjs` | wall time of `integrationTest` ≤ 750 s (relaxed from 720 s, see proposal) |

The changed waits are covered by the tests themselves: each still passes with its assertions intact
(AC-2), and verify runs the suite twice (see Risks).

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | no contract touched |
| P-02 | Specification before code, generated models only | n/a | no API or model change |
| P-03 | Never edit generated code | comply | only hand-written build files, tests and one main class |
| P-04 | Contracts evolve compatibly | n/a | no contract change |
| P-05 | Every state change is recorded in the event log | n/a | no state change |
| P-06 | Kafka only through the transactional outbox | n/a | no publishing code changes; tests only read topics |
| P-07 | Schema changes through new Liquibase changesets | n/a | no schema change |
| P-08 | Concurrency and idempotency are explicit | n/a | no runtime behaviour change; R1's settle read keeps duplicate detection in the tests |
| P-09 | Commands and queries stay separate | n/a | untouched |
| P-10 | State transitions go through the state machine and task pipeline | n/a | untouched |
| P-11 | Layering and conventions | comply | `DeadLetterReader` keeps its public Spring constructor; the new one is package-private for tests. Test support goes in `org.example.oms.testsupport` and `integration.TestWindows` |
| P-12 | Jackson 3 only | n/a | no JSON code |
| P-13 | Errors and validation follow the framework specs | n/a | no error handling change |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | each AC has a script step or test above; `TestTierGuardTest` and the canary are written before the guard and the task |
| P-15 | Observability | n/a | no runtime telemetry change |
| P-16 | Security | n/a | no runtime or secrets change |
| P-17 | Simplicity and dependencies | comply | build changes recorded in D1–D5; no new dependency or plugin |
| P-18 | Modules build standalone | comply | oms-core still builds alone: its `build` and `check` run both test tasks; only the root aggregate changes |
| P-19 | Documentation follows behaviour | comply | testing.md, CLAUDE.md, oms-core README and specs/project.md updated (below) |

## Knowledge Base Updates

- `oms-knowledge-base/delivery/testing.md`: a section "Unit and integration test tasks": the
  `integration` tag and when to use it, `TestTierGuard`, `test` vs `integrationTest` vs `check`, root
  `buildAll` vs `checkAll`, the `TestWindows` rules (R1–R3), and where the results are.
- Outside the knowledge base, same ticket: `CLAUDE.md` (Common Commands, Testing),
  `oms-core/README.md` (test commands), `specs/project.md` (Tests: the two result folders, and that
  one integration test class runs with `./gradlew integrationTest --tests …`).
