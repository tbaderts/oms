# Tasks — SPEC-0196: Make mission-control's core ready for scenario tests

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

- [x] **T-1** Record the final report's baseline with today's code (AC-2)
  - files (under mission-control/): test/server/FinalReport.test.ts, test/support/finalReport.ts, test/fixtures/final-report-baseline.json
  - verify: `cd mission-control && npx vitest run test/server/FinalReport.test.ts` passes
- [x] **T-2** Move `problem`, `sortSamples` and the figure defaults to their layers, and test the layers (AC-7)
  - files (under mission-control/): src/server/http.ts, src/server/run/samples.ts, src/server/config.ts, src/server/run/StackFigures.ts, src/server/api/routes.ts, src/server/ai/, test/repo/layers.test.ts
  - verify: `cd mission-control && npx vitest run test/repo/layers.test.ts` passes
- [x] **T-3** Add `LiveStats` (AC-1)
  - files (under mission-control/): src/server/run/LiveStats.ts, test/server/LiveStats.test.ts
  - verify: `cd mission-control && npx vitest run test/server/LiveStats.test.ts` passes
- [x] **T-4** Keep live counters in `RunStats`, `OrderTracker` and `LoadGenerator` (AC-1, AC-2)
  - files (under mission-control/): src/server/run/{RunStats,OrderTracker,LoadGenerator}.ts and their tests
  - verify: `cd mission-control && npx vitest run test/server/RunStats.test.ts test/server/OrderTracker.test.ts test/server/LoadGenerator.test.ts test/server/FinalReport.test.ts` passes
- [x] **T-5** Take live snapshots from the counters, cap the lists, and keep the final summary (AC-1, AC-2)
  - files (under mission-control/): src/server/run/RunEngine.ts, src/shared/types.ts, package.json, test/server/LiveSnapshot.test.ts
  - verify: `cd mission-control && npx vitest run --no-file-parallelism test/server/LiveSnapshot.test.ts test/server/RunEngine.test.ts test/server/FinalReport.test.ts` passes
- [x] **T-6** End a run that cannot be stored as `FAILED` and serve it (AC-3)
  - files (under mission-control/): src/server/run/RunEngine.ts, src/server/api/routes.ts, src/shared/types.ts, test/server/{RunEngine,api}.test.ts
  - verify: `cd mission-control && npx vitest run test/server/RunEngine.test.ts test/server/api.test.ts` passes
- [x] **T-7** Show failed runs, full issue numbers and the approximation note in the UI (AC-1, AC-3)
  - files (under mission-control/): src/ui/api.ts, src/ui/App.tsx, src/ui/views/{LiveRun,RunList,RunResult}.tsx, test/ui/App.test.tsx
  - verify: `cd mission-control && npx vitest run test/ui` passes
- [x] **T-8** Return whole records from the Kafka reader (AC-5)
  - files (under mission-control/): src/server/kafka/EventConsumer.ts, src/server/run/trackerEvents.ts, src/server/run/RunEngine.ts, test/support/InMemoryEventSource.ts, test/server/EventConsumer.test.ts
  - verify: `cd mission-control && npx vitest run test/server/EventConsumer.test.ts test/server/RunEngine.test.ts test/server/api.test.ts` passes
- [x] **T-9** Start reading at the end offsets taken before the join (AC-4)
  - files (under mission-control/): src/server/kafka/EventConsumer.ts, test/server/KafkaEventSource.test.ts
  - verify: `cd mission-control && npx vitest run test/server/KafkaEventSource.test.ts` passes
- [x] **T-10** Send any command as client, venue or operator (AC-6)
  - files (under mission-control/): src/server/oms/{OmsClient,ClientCredentialsTokens}.ts, src/server/index.ts, src/server/ai/routes.ts, test/server/OmsClient.test.ts
  - verify: `cd mission-control && npx vitest run test/server/OmsClient.test.ts` passes
- [x] **T-11** Stop the scripts from waiting on a failed run (AC-3)
  - files: mission-control/scripts/e2e-run.mjs, mission-control/scripts/write-cost-db.mjs, mission-control/test/server/scriptsFailedRun.test.ts
  - verify: `cd mission-control && npx vitest run test/server/scriptsFailedRun.test.ts` passes
- [x] **T-12** Check the start against a real broker (AC-4)
  - files: none; a temporary script outside the repository
  - verify: 20 times, a record published right after `start` is delivered and no earlier one is
- [x] **T-13** Delete the old design documents (AC-8)
  - files: mission-control/docs/, mission-control/README.md, tools/docs-check/test/repo.test.mjs
  - verify: `npm --prefix tools/docs-check test` passes
- [x] **T-14** Update the documentation (AC-8)
  - files: oms-knowledge-base/tools/mission-control.md, mission-control/README.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base && node tools/docs-check/docs-check.mjs` exits 0
- [x] **T-15** Run the module's checks
  - verify: `cd mission-control && npm run typecheck && npm test` passes
- [x] **T-16** Run the policy check
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

- T-1 comes first: the baseline must be recorded before the code that computes the report is touched.
- T-12 needs Docker for one Kafka container. No load run and no second oms-core instance is started.
