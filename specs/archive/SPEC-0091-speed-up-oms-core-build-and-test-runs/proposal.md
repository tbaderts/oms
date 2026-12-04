# Proposal — SPEC-0091: Speed up oms-core build and test runs

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

A `./gradlew buildAll` now takes over 14 minutes (goal). Nearly all of it is one task,
`oms-core:test`: on 2026-12-03 it ran 06:44:32 → 06:58:22 UTC (13.8 min) for 1026 tests in 173
classes, one class after another in a single JVM. The other modules' tests finish within about two
and a half minutes, in parallel with it.

The time has grown with almost every ticket: the oms-core `check` recorded in spec verify evidence
was about 1 minute on 2026-10-31, 5–8 minutes from SPEC-0048 (2026-11-08), 10 minutes on 2026-11-26
and 14.7 minutes for SPEC-0089 today. In the 2026-12-03 run it splits into:

- about 300 s starting 60 Spring contexts against Testcontainers Postgres and Kafka;
- 442 s of test bodies, of which 313 s are 50 tests of 2 s or more (214 s in the 19 of 5 s or more).
  They mostly wait in real time
  for a retry window, a leader takeover, an unreachable broker, a held outbox row or a "nothing else
  happens" window: `TwoInstanceIntegrationTest` 77 s, `CommandErrorPolicyIntegrationTest` 55 s,
  `DeadLetterReaderTest` 17 s, the outbox-hold tests 27 s.

Every developer build and every agent session pays this, and parallel sessions queue on it
(see the parallel-sessions note in the spec workflow). Doing nothing means it keeps growing by
roughly half a minute per ticket.

This ticket takes two of the four options discussed: shorten the real-time waits (option 2) and
split integration tests from unit tests so the everyday build skips them (option 4). Running test
classes in parallel JVMs and merging Spring contexts are left for later.

## What Changes

- oms-core gets a separate **`integrationTest`** Gradle task for the tests that need Docker
  (Testcontainers Postgres or Kafka). `test` runs the rest: plain unit tests and Spring slices that
  need no container.
- `check` in oms-core depends on both, so `./gradlew check` (the spec verify command, unchanged in
  `specs/config.json`) and anything else that runs `check` still runs every test.
- The root **`buildAll`** runs `assemble` and `test` in every included build: compiling, packaging
  and unit tests, no oms-core integration tests. A new root **`checkAll`** runs `check` in every
  included build, the full suite.
  - **BREAKING (developer workflow only):** `./gradlew buildAll` and root `./gradlew build` no longer
    run oms-core's integration tests. Anyone who relied on them as a full check uses `checkAll`.
    No runtime, contract or data change.
- The slowest integration tests wait less wall-clock time: test-only timing settings (retry window,
  back-off, leader lease and poll intervals, broker and consumer timeouts) and the tests' own
  sleeps and negative-assertion windows are shortened. Each test keeps asserting the same outcome.
- `CLAUDE.md`, `oms-core/README.md`, `oms-knowledge-base/delivery/testing.md` and
  `specs/project.md` say which task runs what.

## Scope

### In scope

- The `test` / `integrationTest` split in oms-core, and `check` running both.
- Root `buildAll` (quick) and `checkAll` (full).
- Shorter test-side waits in oms-core integration tests: the 50 tests of 2 s or more in the
  2026-12-03 baseline (`baseline-2026-12-03-tests.tsv` in this folder).
- The documentation listed above.

### Out of scope

- Running test classes in parallel forks (`maxParallelForks`), per-worker databases and topics.
- Merging or reducing Spring contexts (`isolate(...)` worlds).
- The same split in oms-streaming-service, oms-exchange-simulator and oms-price-service. Their
  tests take 1–2 minutes and run alongside oms-core, so they are not what makes `buildAll` slow.
- Any change to production defaults in `src/main/resources/application.yml`: only test-side values
  change.
- Removing, disabling or weakening tests to save time.

## Acceptance Criteria

- **AC-1** — Given Docker is not available to the build (for example `DOCKER_HOST` pointing at a
  port with nothing listening), when `./gradlew test` runs in oms-core, then it passes with no
  failures and no skipped tests, and no Testcontainers container is started.
- **AC-2** — Given the list of test methods in the 2026-12-03 baseline run of oms-core `test`
  (1026 test cases, `baseline-2026-12-03-tests.tsv`), plus any test added by this ticket, when `./gradlew check` runs in oms-core, then every one of those test methods
  is executed exactly once across the `test` and `integrationTest` results and passes; none is
  missing, duplicated or skipped.
- **AC-3** — Given an integration test that fails, when `./gradlew check` runs in oms-core, then
  the build fails, naming the `integrationTest` task.
- **AC-4** — Given the repository root, when `./gradlew buildAll` runs, then the task graph
  includes `:oms-core:test` and the other builds' `assemble` and `test`, and does not include
  `:oms-core:integrationTest`; and when `./gradlew checkAll` runs, then `:oms-core:integrationTest`
  is included.
- **AC-5** — Given the same machine as the baseline, when oms-core `test` runs with its inputs
  changed (`--rerun`), then it finishes in under 3 minutes.
- **AC-6** — Given the 50 test methods that took 2 s or more in the 2026-12-03 baseline (313 s in
  total, listed in `baseline-2026-12-03-tests.tsv`), when oms-core `check` runs, then those methods
  take, across the `test` and `integrationTest` results, at most 240 s in total, as reported by the JUnit XML results. (The design found about
  77 s of cuttable waiting; most of the rest is starting extra instances, replay, migrations and real
  concurrency, which only context reuse, out of scope, would shorten.)
- **AC-7** — Given the same machine as the baseline, when oms-core `check` runs with tests rerun,
  then `integrationTest` takes at most 750 s (12.5 minutes), down from the 13.8-minute baseline of
  `test`. (First measured at 727 s against an earlier 720 s target; the requester relaxed it to 750 s
  on 2026-12-03 to leave room for run-to-run variation. Most of the rest is per-class context
  startup, out of scope.)

## Impact

| Area | Impact |
|---|---|
| Modules | oms-core (build.gradle, test sources and test config); oms-knowledge-base (delivery/testing.md). Also outside modules: root `build.gradle`, `CLAUDE.md`, `specs/project.md`. |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | none at runtime. Developers and agents: `buildAll` no longer runs oms-core integration tests; `checkAll` and module `check` do. |
| Knowledge base | `delivery/testing.md` (how tests are split and run); possibly `delivery/ci-cd.md` if it names `buildAll`. |

## Open Questions

- [resolved] Which tests count as integration tests? → assumption: every test class that needs a
  Testcontainers container (Postgres or Kafka), directly or through
  `AbstractKafkaPostgresIntegrationTest`, wherever its package or name. Spring slices with no
  container, such as `@WebMvcTest`, stay unit tests.
- [resolved] Should spec verify keep running every test? → assumption: yes. `./gradlew check`
  stays the verify command and depends on `integrationTest`; `specs/config.json` is unchanged.
- [resolved] Should root `build` stay full? → assumption: no, it follows `buildAll` (quick), since
  the goal asks for a quick `buildAll` and root `build` only delegates to it. `checkAll` is the full
  run. Cheap to reverse.
- [resolved] Split the other JVM modules too? → assumption: not in this ticket (see Out of scope).
  Their integration tests keep running in `test` and so in `buildAll`, adding about 1–2 minutes in
  parallel with oms-core's unit tests.
- [resolved] Timing targets depend on the machine. → assumption: AC-5 to AC-7 are measured on the
  developer machine the baseline came from (16 cores, Docker Desktop), against the 2026-12-03 run.
