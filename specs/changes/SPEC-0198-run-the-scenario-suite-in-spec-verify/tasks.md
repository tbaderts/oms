# Tasks — SPEC-0198: Run the scenario suite in spec verify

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

- [x] **T-1** Write `stackVerification.test.ts` with replaced calls failing, then `StackVerification.ts`: look, build, start in two steps, wait, run the suite, restore; export `checkNoActiveRun` from `preflight.ts` (AC-2, AC-3, AC-4, AC-5)
  - files: mission-control/test/server/stackVerification.test.ts, mission-control/test/stack/support/StackVerification.ts, mission-control/test/stack/support/preflight.ts
  - verify: `cd mission-control && npx vitest run test/server/stackVerification.test.ts && npm run typecheck` passes
- [x] **T-2** Write the tests of the real command failing (Docker missing, Ctrl-C while starting, with stand-ins for `docker`, `npm` and `gradlew`), then `verifyStack.ts` and the script `verify:stack` (AC-4, AC-5)
  - files: mission-control/test/server/stackVerification.test.ts, mission-control/test/stack/support/verifyStack.ts, mission-control/package.json
  - verify: `cd mission-control && npx vitest run test/server/stackVerification.test.ts && npm run typecheck` passes
- [x] **T-3** Write `stack-module.test.mjs` failing, then add the module `stack`, its `impacts`, `lock`, `heavy` and `inputs` to the configuration (AC-1, AC-2, AC-6, AC-7)
  - files: specs/tools/stack-module.test.mjs, specs/config.json
  - verify: `cd specs/tools && node --test stack-module.test.mjs` passes
- [x] **T-4** Except `stack` from the two CI checks with `LOCAL_ONLY`, and pin that list with a test (AC-1)
  - files: specs/tools/ci-workflow.test.mjs
  - verify: `cd specs/tools && node --test ci-workflow.test.mjs` passes
- [x] **T-5** Run `npm run verify:stack` on the real stack: with a stopped container and with a running container of an older oms-core image (AC-3, AC-5)
  - files: none
  - verify: both runs exit 0, the jar in the oms-core container has the SHA-256 of the one in `build/libs`, and afterwards the same services run as before
- [x] **T-6** Update the knowledge base pages of design.md, `specs/project.md` and `mission-control/README.md` (AC-1, AC-5, AC-6)
  - files: oms-knowledge-base/delivery/{testing,ci-cd,spec-driven-development,software-factory}.md, oms-knowledge-base/tools/mission-control.md, oms-knowledge-base/log.md, specs/project.md, mission-control/README.md, tools/docs-check/docs-check.mjs, tools/docs-check/test/fixtures/valid/specs/config.json
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base && node tools/docs-check/docs-check.mjs` exits 0
- [x] **T-7** Run the policy check (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8)
  - files: none
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

- AC-8 is proven at the verify stage: this ticket has mission-control, so its own `spec verify` runs the timing test and
  then the scenarios.
- T-6 also changes `tools/docs-check`: its rule MODULE-LINKS wants a README link to the folder of every module of
  `specs/config.json`, and `stack` has none. It now stands next to `spec-tooling`, which was left out for the same reason.
- T-5: the first live run failed, because the Schema Registry ended before Kafka answered. The start order was changed
  (design D9) and both runs were repeated; both passed, in about 3 minutes each.
- After the first `spec verify`: `specs/README.md` was put back, because it must equal the copies in the sibling repositories,
  and the test that pins the heavy modules (`queue.test.mjs`) now has `stack` too.
