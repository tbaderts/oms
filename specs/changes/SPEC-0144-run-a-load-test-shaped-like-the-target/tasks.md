# Tasks — SPEC-0144: Run a load test shaped like the target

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

- [x] **T-1** Write `LoadGenerator.test.ts` "spreads 1,000 orders over 50 accounts" and "sends to two targets in turn", and `RunStore.test.ts` "reads a run stored before SPEC-0144" failing. Then add the optional `targets` and `accounts` to `runConfig` with `targetsOf` and `accountsOf`, the optional `account` and `target` on `OrderSample`, and make `LoadGenerator` take `clients` and `accounts`: target index `seq % targets`, account index `floor(seq / targets) % accounts`, both reported by `onSend` (AC-1, AC-2)
  - files: mission-control/src/shared/types.ts, mission-control/src/server/run/LoadGenerator.ts, mission-control/test/server/LoadGenerator.test.ts, mission-control/test/server/RunStore.test.ts
  - verify: `cd mission-control && npx vitest run test/server/LoadGenerator.test.ts test/server/RunStore.test.ts` and `npm run typecheck` pass
- [x] **T-2** Write `Preflight.test.ts` (new) "refuses a second target off the allowlist", `api.test.ts` "a target off the allowlist sends nothing", and `RunEngine.test.ts` "reports sends per account" and "reports sends per target" failing. Then run the allowlist and health checks for every target in `Preflight` (the first failing target refuses the run and is named in the detail), call `EngineDeps.client` once per target and close every client, tally sends per account and sends, creates and errors per target, and add `sendEndedAt`, `executions`, `achievedExecutionRate`, `accounts` and `targets` to `RunSummary` (AC-1, AC-2)
  - files: mission-control/src/server/run/Preflight.ts, mission-control/src/server/run/RunEngine.ts, mission-control/src/server/run/RunStats.ts, mission-control/src/shared/types.ts, mission-control/test/server/Preflight.test.ts, mission-control/test/server/api.test.ts, mission-control/test/server/RunEngine.test.ts
  - verify: `cd mission-control && npx vitest run test/server/Preflight.test.ts test/server/api.test.ts test/server/RunEngine.test.ts` and `npm run typecheck` pass
- [x] **T-3** Write `StackFigures.test.ts` (new) "reads every figure", "an empty result is missing, not 0" and "a failed query is missing", and `RunEngine.test.ts` "stores the stack figures with the run" failing. Then add `server/run/StackFigures.ts` with `stackFigures(mimirUrl, window)` and the queries of the design's table (`MC_DB_NAME` and `MC_COMMAND_GROUP` override the constants), inject it as `EngineDeps.figures`, save the finished run at once, wait `MC_FIGURES_SETTLE_MS` (default 45,000; tests inject 0) with the run still active, read the figures and save the run again with `stack` (AC-3)
  - files: mission-control/src/server/run/StackFigures.ts, mission-control/src/server/run/RunEngine.ts, mission-control/src/server/config.ts, mission-control/src/shared/types.ts, mission-control/test/server/StackFigures.test.ts, mission-control/test/server/RunEngine.test.ts
  - verify: `cd mission-control && npx vitest run test/server/StackFigures.test.ts test/server/RunEngine.test.ts` and `npm run typecheck` pass
- [x] **T-4** Write `test/ui/RunResult.test.tsx` "shows no data for a missing figure" failing. Then add the "Targets" and "Accounts" fields to `RunLauncher` (comma or line separated; empty means the single value as today) and, to `RunResult`, the "Stack figures" table with "no data" for a missing figure, the note on a send window shorter than two export intervals, and the spread per target and per account (AC-1, AC-2, AC-3)
  - files: mission-control/src/ui/views/RunLauncher.tsx, mission-control/src/ui/views/RunResult.tsx, mission-control/test/ui/RunResult.test.tsx
  - verify: `cd mission-control && npx vitest run test/ui/RunResult.test.tsx` and `npm run typecheck` pass
- [x] **T-5** Write `test/repo/presets.test.ts` (new) failing: the preset parses as a run configuration, and every account is an active row of `oms-core/src/main/resources/db/changelog/data/027-accounts.csv`. Then add `presets/target-shape.json` (50 seeded accounts, the targets `http://localhost:8090` and `http://localhost:8095`, MARKET BUY AAPL 100 on XSIM, 120 s per step, completion timeout 120 s, `expectedFillsPerOrder: 5`, the rates 50, 100, 150, 200) and `scripts/target-run.mjs`: one run per rate through `POST /mc/runs`, waiting for each run and its figures, one table row per step, stopping after the first step that is not sustained by the rule of the design (AC-5)
  - files: mission-control/presets/target-shape.json, mission-control/scripts/target-run.mjs, mission-control/test/repo/presets.test.ts
  - verify: `cd mission-control && npx vitest run test/repo/presets.test.ts` passes, and `node scripts/target-run.mjs --help` prints its usage
- [x] **T-6** Write `ComposeTwoInstanceOptionTest#theSecondInstanceIsBehindAProfile` failing in oms-core (reads `../docker-compose.yml` with SnakeYAML as `SchemaRegistrationConfigTest` does: `oms-core-2` has the profile `two-instances`, maps `8095:8090`, waits for a healthy `oms-core`, and no default service depends on it). Then add the anchor, `JAVA_TOOL_OPTIONS: ${OMS_CORE_JAVA_TOOL_OPTIONS:-}` and the service `oms-core-2` to the root `docker-compose.yml`, and write `oms-core/scripts/two-instance-smoke-test.ps1` with the five checks of the design (AC-4)
  - files: docker-compose.yml, oms-core/src/test/java/org/example/oms/config/ComposeTwoInstanceOptionTest.java, oms-core/scripts/two-instance-smoke-test.ps1
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.config.ComposeTwoInstanceOptionTest'` passes, and `docker compose config` and `docker compose --profile two-instances config` exit 0
- [x] **T-7** Write `test/server/writeCostProfile.test.ts` (new) "counts the samples per serialization" failing, on a recorded excerpt of `jfr print --events jdk.ExecutionSample --stack-depth 96`. Then add `scripts/write-cost-profile.mjs` (samples whose stack holds `CommandDispatcher.dispatch` and, of those, `LoadedOrders.remember`, `LoadedOrders.toJson` and `OrderSnapshotCodec.encode`; ms per fill and share per method) and `scripts/write-cost-db.mjs` (the statement capture with `log_min_duration_statement` reset in a `finally` step; the three `pgbench` comparisons in the schema `write_cost_profile`, 8 clients, 30 s per variant, three alternating repetitions, the median; the schema dropped at the end) (AC-7)
  - files: mission-control/scripts/write-cost-profile.mjs, mission-control/scripts/write-cost-db.mjs, mission-control/test/server/writeCostProfile.test.ts, mission-control/test/fixtures/jfr-execution-samples.txt
  - verify: `cd mission-control && npx vitest run test/server/writeCostProfile.test.ts` passes, and `node scripts/write-cost-db.mjs --help` prints its usage
- [ ] **T-8** STOP unless `node specs/tools/spec.mjs list` shows SPEC-0142 and SPEC-0143 as `done`, and the maintainer has agreed to `docker compose --profile two-instances down -v`, which deletes the local databases and Kafka data. Then: commit state clean, `./gradlew bootJar` in oms-core and oms-exchange-simulator, the fresh stack with `SIMULATOR_FILL_MODEL=fixed SIMULATOR_FILL_SLICES=5` and the profile `two-instances`, and the smoke test. Keep its output as evidence (AC-4)
  - files: specs/changes/SPEC-0144-run-a-load-test-shaped-like-the-target/evidence/two-instance-smoke-test.txt
  - verify: `powershell -File oms-core/scripts/two-instance-smoke-test.ps1` exits 0 on the fresh stack
- [ ] **T-9** Run the measurement on that stack, with nothing else running on the machine: mission control host-native, the warm-up of 20 orders/s for 60 s (discarded), then `node scripts/target-run.mjs presets/target-shape.json`. Copy each step's `run.json` to the reports folder of the assessment (configuration, summary with stack figures, per-second series; no samples) and note the alerts that fired from `docker logs alert-sink` (AC-5, AC-6)
  - files: oms-knowledge-base/architecture/assessments/load-target-2026-12-reports
  - verify: the reports folder has one JSON file per step run, each with `summary.stack` present, and the script's table names each step as sustained, not sustained or generator-limited
- [ ] **T-10** Run the write-cost profile on the same stack and data: restart both instances with the flight recording through `OMS_CORE_JAVA_TOOL_OPTIONS`, one 120 s step at the highest sustained rate, stop `oms-core`, copy the recording out and run `write-cost-profile.mjs` on it; then the statement capture and `write-cost-db.mjs`. Keep both outputs as evidence. For each cost of 5% or more of a fill's time, file a ticket with `node specs/tools/spec.mjs new` (AC-7)
  - files: specs/changes/SPEC-0144-run-a-load-test-shaped-like-the-target/evidence/write-cost-profile.txt, specs/changes/SPEC-0144-run-a-load-test-shaped-like-the-target/evidence/write-cost-db.txt
  - verify: both outputs give ms per fill and a share for their costs, `SHOW log_min_duration_statement` in the `postgres` container answers `-1`, and the schema `write_cost_profile` is gone
- [ ] **T-11** Write `test/repo/targetAssessment.test.ts` (new) failing: "every step row is complete and has its report", "states the highest sustained rate and its limit", "states a share and a verdict per write cost" and "the index lists the assessment". Then write the assessment `load-target-<date>.md` (type `Assessment`, `point_in_time: true`) with the fixed parts of the design: "Run configuration", "Steps" with the limiting hop read by the design's table and the figures that decided it, the line `Highest sustained rate: <n> orders/s` and, below 200, `Limiting hop: <hop>`, "Write costs" with ms per fill, share and verdict (a "change" row names its ticket), and "What carries over". List it in `assessments/index.md` (AC-5, AC-6, AC-7, AC-8)
  - files: oms-knowledge-base/architecture/assessments/load-target-2026-12.md, oms-knowledge-base/architecture/assessments/index.md, mission-control/test/repo/targetAssessment.test.ts
  - verify: `cd mission-control && npx vitest run test/repo/targetAssessment.test.ts` passes, and `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0
- [ ] **T-12** Update the remaining documentation: `tools/mission-control.md` (targets, accounts, stack figures and what a missing one means, the stepped run, the profile scripts), `infrastructure/local-docker-stack.md` (the `two-instances` profile, port 8095, `OMS_CORE_JAVA_TOOL_OPTIONS`, the smoke test), `log.md` (R-22 and R-21 closed, the follow-up tickets named), `mission-control/README.md` and the Docker section of `CLAUDE.md` (one line each) (AC-8)
  - files: oms-knowledge-base/tools/mission-control.md, oms-knowledge-base/infrastructure/local-docker-stack.md, oms-knowledge-base/log.md, mission-control/README.md, CLAUDE.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` and `node tools/docs-check/docs-check.mjs` exit 0, and `cd mission-control && npx vitest run test/repo` passes
- [ ] **T-13** Run spec verify (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8)
  - files: none
  - verify: `node specs/tools/spec.mjs verify SPEC-0144` exits 0

## Notes

- T-1 to T-7 are code and can be done before SPEC-0142 and SPEC-0143 are finished. T-8 to T-11
  are the measurement and wait for both.
- T-8 deletes the development stack's volumes. It is done only on the maintainer's word in the
  session, not on an earlier general go-ahead.
- T-9 and T-10 need a quiet machine: no verify run, no other load, no second compose project.
  A step that is generator-limited is void; if every step is, stop and record it.
- The assessment's file name and its reports folder carry the date of the run; `2026-12` in T-9
  and T-11 stands for it.
- `oms_outbox_dwell_bucket` has series only on an image built after SPEC-0139; the fresh build of
  T-8 provides it. A figure that is still missing is reported as missing.

### Found while implementing T-1 to T-7 (2026-12-24)

- **The smoke test is a Node script**, `oms-core/scripts/two-instance-smoke-test.mjs`, not PowerShell: PowerShell
  is not installed on the development host. The five checks are those of the design. T-8 runs
  `node oms-core/scripts/two-instance-smoke-test.mjs`.
- **The recording needs a deeper stack.** `CommandDispatcher.dispatch` is up to 90 frames above a serialization in
  a real recording, and the flight recorder keeps 64 by default. T-10 adds
  `-XX:FlightRecorderOptions=stackdepth=256` to `OMS_CORE_JAVA_TOOL_OPTIONS`.
- **Only samples of a fill count.** Every command passes `CommandDispatcher.dispatch`, so the samples must also hold
  `ExecutionCommandProcessor.process`. Otherwise creates and acks would be charged to the fills.
- **The statement comparison uses one client**, not eight: every repetition locks the same order. The `pgbench`
  sessions do not wait for the commit's flush, which is the same in both variants and hid their difference.
- **A run is listed once while its figures are awaited**: it is stored and still active then, so `GET /mc/runs`
  leaves the stored copy out.
- **`SchemaRegistrationConfigTest` changed**: `oms-core-2` inherits `KAFKA_AUTO_REGISTER_SCHEMAS` from `oms-core`.
- **Tried out**: the profile script on a flight recording of `FillNotionalIntegrationTest`, the database script on a
  throwaway Postgres 18.6 with that test's statement log and data. The logging was reset and the schema dropped.
  The figures of these trials are not part of the assessment.

### T-8 tried and stopped (2026-12-25)

The maintainer agreed to the fresh stack, and to skip the measurement if this laptop cannot carry it.

- The stack was built from commit a9b3bab, with new database volumes and only the services the run needs.
  oms-query, the UI, the streaming service and Grafana were left out.
- oms-core took 185 s to start, so its health check failed before that and `oms-core-2` did not start with it.
  `oms-core/Dockerfile` now has a start period of 240 s. This fix has not been tried on a running stack.
- With both instances up and no load, the Docker VM (3.7 GB, 4 CPUs) had 64 MB available, 0 MB of 1 GB swap free
  and a load of 30 to 60. The smoke test passed its health and leader checks; both creates timed out after 10 s.
- **No load step was run, and there are no figures.** Any figure would have measured swapping.
- To continue on another machine: about 8 GB for Docker, then T-8 as written, with the Node smoke test.
- T-12 is written except for closing R-21 and R-22 and for the assessment, so it stays open.
