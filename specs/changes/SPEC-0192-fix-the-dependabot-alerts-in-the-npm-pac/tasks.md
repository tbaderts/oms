# Tasks — SPEC-0192: Fix the Dependabot alerts in the npm packages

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

- [x] **T-1** Update vite, vitest and hono in mission-control (AC-1, AC-5)
  - files: mission-control/package.json, mission-control/package-lock.json
  - verify: in mission-control, `npm ci` with npm 10 exits 0; `npm audit --json` has none of the six ids of AC-1, and had all six before; `npm ls` exits 0
- [x] **T-2** Run mission-control's tests, type check and build on the new versions (AC-3, AC-4)
  - files: none expected
  - verify: in mission-control, `npm test`, `npm run typecheck` and `npm run build` exit 0; `npx vitest list --json` names the same tests as before the change
- [x] **T-3** Update vite, vitest and minimatch in oms-ui/frontend (AC-2, AC-5)
  - files: oms-ui/frontend/package.json, oms-ui/frontend/package-lock.json
  - verify: in oms-ui/frontend, `npm ci` with npm 10 exits 0; `npm audit --json` has none of the six ids of AC-2, and had all six before; `npm ls` names no conflict that was not there before
- [x] **T-4** Adapt the two oms-ui test files to Vitest 4 (AC-3)
  - files: oms-ui/frontend/src/services/OMSApiService.test.ts, oms-ui/frontend/src/services/orderTicket.test.ts
  - verify: `OMSApiService.test.ts` fails before the edit; after it, `npx vitest run src/services/OMSApiService.test.ts src/services/orderTicket.test.ts` passes
- [x] **T-5** Run oms-ui's whole test suite, lint, type check and build (AC-3, AC-4)
  - files: none expected
  - verify: in oms-ui/frontend, `npm test`, `npm run lint`, `npx tsc --noEmit` and `npm run build` exit 0; `npx vitest list --json` names the same tests as before the change, apart from the seven `%p` titles
- [x] **T-6** Open both production builds in a browser (AC-6)
  - files: none
  - verify: a one-off script with headless Chrome finds text on the first page of each build and no script error
- [x] **T-7** Review the version changes of runtime packages in both lock files (AC-1, AC-2)
  - files: none
  - verify: a comparison of the lock files with `HEAD` shows that `hono` is the only runtime package whose version changed
- [x] **T-8** Run the policy check
  - files: none
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

T-1 with T-2, and T-3 with T-4 and T-5, do not depend on each other. T-6 and T-7 need both.
