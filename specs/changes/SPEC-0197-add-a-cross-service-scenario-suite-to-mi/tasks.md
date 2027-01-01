# Tasks — SPEC-0197: Add a cross-service scenario suite to mission-control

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

- [x] **T-1** Add `OmsClient.query(path)` and let `orderEvents` use it (AC-7)
  - files: mission-control/src/server/oms/OmsClient.ts, mission-control/test/server/OmsClient.test.ts
  - test first: the token is sent, status and body come back, no HTTP answer throws
  - verify: `cd mission-control && npx vitest run test/server/OmsClient.test.ts` passes
- [x] **T-2** Decode Avro decimals and collect the run's Kafka records (AC-7)
  - files: mission-control/test/stack/support/decimals.ts, mission-control/test/stack/support/OrderRecords.ts, mission-control/test/server/stackRecords.test.ts
  - test first: decimals negative, zero, null and with eight places, encoded with the contract's schema; other sessions ignored; repeats dropped; waiting ends on a match and at the limit
  - verify: `cd mission-control && npx vitest run test/server/stackRecords.test.ts` passes
- [x] **T-3** Check the stack before the first command (AC-3, AC-4)
  - files: mission-control/test/stack/support/stackConfig.ts, mission-control/test/stack/support/preflight.ts, mission-control/test/server/stackPreflight.test.ts
  - test first: one case per service, a host that is not allowed, a hanging service, several problems at once; Mission Control not running, idle, busy, unclear
  - verify: `cd mission-control && npx vitest run test/server/stackPreflight.test.ts` passes
- [x] **T-4** Create orders, send commands and wait for messages, with the failure text and the clean-up (AC-2)
  - files: mission-control/test/stack/support/ScenarioRun.ts, mission-control/test/server/stackScenario.test.ts
  - test first: the `reaches`, failure text and clean-up cases of the Test Strategy
  - verify: `cd mission-control && npx vitest run test/server/stackScenario.test.ts` passes
- [x] **T-5** Check the consistency of an order at its end state (AC-7)
  - files: mission-control/test/stack/support/ScenarioRun.ts, mission-control/test/server/stackScenario.test.ts
  - test first: a gap, a wrong order, a differing quantity or state, a differing event log and a message after the end state each fail
  - verify: `cd mission-control && npx vitest run test/server/stackScenario.test.ts -t consistency` passes
- [x] **T-6** Add the suite's configuration, global setup, `scenario()` and the command `test:stack` (AC-2, AC-3, AC-4)
  - files: mission-control/vitest.stack.config.ts, mission-control/test/stack/support/globalSetup.ts, mission-control/test/stack/support/scenario.ts, mission-control/test/fixtures/stack/, mission-control/test/server/stackSuite.test.ts, mission-control/package.json, mission-control/.gitignore, mission-control/tsconfig.json
  - test first: the three child-process tests of the Test Strategy
  - verify: `cd mission-control && npx vitest run test/server/stackSuite.test.ts` passes
- [x] **T-7** Add the fill, IOC and bust scenarios (AC-5, AC-7)
  - files: mission-control/test/stack/fills.scenario.ts
  - verify: on the compose stack, `cd mission-control && npm run test:stack -- test/stack/fills.scenario.ts` passes
- [x] **T-8** Add the cancel and replace scenarios (AC-5, AC-7)
  - files: mission-control/test/stack/requests.scenario.ts
  - verify: on the compose stack, `cd mission-control && npm run test:stack -- test/stack/requests.scenario.ts` passes
- [x] **T-9** Add the venue reject and repeated client order id scenarios (AC-5, AC-6, AC-7)
  - files: mission-control/test/stack/refusals.scenario.ts
  - verify: on the compose stack, `cd mission-control && npm run test:stack -- test/stack/refusals.scenario.ts` passes
- [x] **T-10** Prove that `npm test` starts no scenario (AC-8)
  - files: mission-control/test/repo/stackSuite.test.ts
  - verify: `cd mission-control && npx vitest run test/repo/stackSuite.test.ts` passes
- [x] **T-11** Run the whole suite twice in a row on the compose stack (AC-1)
  - verify: `cd mission-control && npm run test:stack && npm run test:stack` exits 0
- [x] **T-12** Update the knowledge base and the README (AC-1)
  - files: the pages in design.md → Knowledge Base Updates, mission-control/README.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` and `node tools/docs-check/docs-check.mjs` report no error
- [x] **T-13** Type check and test the module (AC-8)
  - verify: `cd mission-control && npm run typecheck && npm test` passes
- [x] **T-14** Run the policy check
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

T-7, T-8, T-9 and T-11 need the running compose stack with a healthy oms-core, and no load run. The others need neither.
Scenarios are tests themselves, so T-7 to T-9 have no separate test to write first.
