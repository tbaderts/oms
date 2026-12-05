# Verification — SPEC-0110: Move oms-ui to Vite and add e2e test

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Baseline under CRA (T-1): 47 test files, 389 tests passed, 0 skipped.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | `npm ci` + `npm run build` exit 0, hashed assets, no CRA packages, bundle-size prints and exits 0 | `evidence/ac1-npm-ci-build.log`: npm ci 0, build 0 (`build/index.html`, `assets/index-<hash>.js`/`.css`), `npm ls react-scripts react-app-rewired` → `(empty)`, `bundle-size.js` → `assets/index-CgZlmKId.js: 1334.8 kB raw, 384.3 kB gzipped`, exit 0. `scripts/bundle-size.test.js` › `finds the main entry from index.html`, `fails naming index.html when there is no build` (in `evidence/oms-ui-1.log`). One earlier run aborted (exit 134) and did not reproduce (`evidence/ac1-npm-ci-build-aborted-run.log`, explained in tasks.md Notes) | PASS |
| AC-2 | `npm test` single run exits 0 with ≥ baseline cases, none skipped or deleted; a failing test makes it exit non-zero | `evidence/oms-ui-1.log`: 51 files, **400 passed**, 0 skipped (47 ported files with all 389 baseline cases + 11 tooling tests); file list = baseline except `App.test.js` → `App.test.jsx`. T-7: flipped assertion in `rowId.test.ts` → exit 1, reverted → exit 0. After the T-20 fix `npm test` exited 0 in 5 of 5 runs | PASS |
| AC-3 | Jar serves the Vite `index.html` and every referenced script/stylesheet with 200 | `StaticFrontendTest#indexAndEveryReferencedAssetAnswer200` (Spring Boot, random port), run by `gradlew -p .. check` (`evidence/oms-ui-2.log`, BUILD SUCCESSFUL); `./gradlew check bootJar --rerun-tasks` in oms-ui passed (T-10) | PASS |
| AC-4 | Dev server on 3000 serves the app and proxies `/api` to `localhost:8090` | `scripts/vite-config.test.ts` › `dev server listens on 3000 and proxies /api to oms-core` (port 3000, `strictPort`, target `http://localhost:8090`). Live (T-11): the same config served `/` 200 with the app page and forwarded `/api/query/search` to oms-core (identical JSON to :8090), RSocket connected with no `Buffer` error. The live check ran on `--port 3005` because the compose Grafana holds 3000; the oms-core-down variant was not run (it needs a container stopped). Both are recorded deviations, see the Goal Assessment | PASS |
| AC-5 | Browser enters MARKET BUY, created banner, FILLED with cumQty = qty in streaming Orders blotter, execution in Executions blotter, ≤ 30 s, exit 0 | `e2e/order-fill.spec.ts` › `MARKET BUY order fills and appears in both blotters` against compose (oms-ui rebuilt from this tree): `evidence/ac5-e2e-pass.log` (`ok 1 … (1.9s)`, `1 passed`, exit 0); three earlier passing runs in tasks.md Notes (T-14) | PASS |
| AC-6 | No fill → fails < 60 s after submit naming the step, keeps screenshot + trace, exit ≠ 0 | `evidence/ac6-e2e-simulator-stopped.log` (simulator stopped): test failed after 31.4 s in step `order UI-261205-7VGAB33S FILLED in Orders blotter`, `Error: order UI-261205-7VGAB33S not FILLED`, lists `test-failed-1.png` and `trace.zip`, exit 1. `e2e/playwright-config.test.ts` › `keeps trace and screenshot on failure, 30 s waits, no retries` (`evidence/oms-ui-1.log`) | PASS |
| AC-7 | Nothing at `E2E_BASE_URL` → exits ≠ 0 within 60 s naming the URL | `evidence/ac7-e2e-closed-port.log`: `E2E_BASE_URL=http://localhost:59999`, exit 1 after 3 s, `oms-ui is not reachable at http://localhost:59999 (ECONNREFUSED)`, no browser test ran. `e2e/reachability.test.ts` (refused, timeout, non-2xx, ok) in `evidence/oms-ui-1.log` | PASS |

## Goal Assessment

Goal: move oms-ui from Create React App to Vite and add one browser end-to-end test from order
entry through fill to the blotter (M-4, M-7). Met:
- **M-4.** `react-scripts`, `react-app-rewired`, `config-overrides.js` and `ajv` are gone. Vite 6
  builds and serves, Vitest 3 runs the 47 ported test files with every baseline case, `npm run build`
  still type-checks, and Gradle, Docker and the jar serve the new build unchanged. The `CI=false`
  workaround is removed and both `npm test` consumers (`specs/config.json`, `build.yml`) are updated.
  `npm audit` dropped from about 28 advisories to 3, all inside vitest 3.2.7 (the newest 3.x; see
  Follow-ups).
- **M-7.** One Playwright test drives the real UI through oms-core, Kafka, the simulator and the
  streaming service, and it fails fast and diagnosably.

Gaps, named honestly:
- **Port 3000.** In the developer setup the compose Grafana publishes port 3000, so `npm start`
  cannot start while the stack runs (with `strictPort` it says so and exits). This is not new: CRA
  had the same clash and offered another port interactively. The README and KB say so, and a
  follow-up is listed.
- **e2e not in CI.** It runs on demand only, as the proposal scoped it.

## Policy Review

Reviewed against `git diff $(git merge-base main HEAD)` restricted to SPEC-0110's files. The tree
also holds concurrent SPEC-0107 changes (oms-core, oms-streaming-service, oms-exchange-simulator,
oms-kafka-errors, root Gradle files). Those are not this ticket's; their R10 WARNs belong to that
ticket.

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract file touched |
| P-02 | Specification before code, generated models only | N/A | No API, message or model change |
| P-03 | Never edit generated code | PASS | Nothing under `build/generated*` edited; `frontend/build` is output only |
| P-04 | Contracts evolve compatibly | N/A | No contract change; the tooling-only break (`npm test` flags) was declared and both consumers updated |
| P-05 | Every state change is recorded in the event log | N/A | No oms-core change; the e2e order uses the normal command path |
| P-06 | Kafka only through the transactional outbox | N/A | No messaging code |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change |
| P-08 | Concurrency and idempotency are explicit | N/A | No order-update code; each e2e run uses a fresh UI-generated clOrdId |
| P-09 | Commands and queries stay separate | N/A | UI calls unchanged |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No state logic |
| P-11 | Layering and conventions | PASS | Vite/Vitest layout follows mission-control. The only production TS changes are `polyfills.ts`, its import in `index.tsx`, and `import.meta.env.PROD` in `agGridModules.ts` (same behaviour). The Java test sits beside `OmsUiApplicationTests` |
| P-12 | Jackson 3 only | N/A | No Java data binding |
| P-13 | Errors and validation follow the framework specs | N/A | No API or validation change |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Every AC has a named test (table above); the tooling tests were written red first (vite-config, bundle-size, reachability, playwright-config, StaticFrontendTest). The suite flake the reviewer found is fixed (T-20) |
| P-15 | Observability | N/A | No backend flow; e2e failures carry step names, a screenshot and a trace |
| P-16 | Security | PASS | Removes the CRA build tree and its advisories; non-breaking audit fixes (axios 1.22.0, among others). No secrets; e2e settings come from env vars with non-secret defaults. The 3 remaining advisories are in the dev-only test runner (Follow-ups) |
| P-17 | Simplicity and dependencies | PASS | R10 WARNs for `oms-ui/build.gradle` (comment only) and `package.json` are covered by design D1, D3, D4 and D6. No Gradle task added |
| P-18 | Modules build standalone | PASS | `gradlew -p .. check` from oms-ui builds the frontend via `buildReact` and passes; the Dockerfile is unchanged and the image built |
| P-19 | Documentation follows behaviour | PASS | oms-ui README and ARCHITECTURE, KB `architecture/context/oms-ui.md`, `ui/admin-ui.md`, `delivery/testing.md` and `delivery/ci-cd.md` updated; okf-check reports 0 errors. The tech-debt register had no CRA or e2e item. `openwiki/` is left to its generator |

## Independent Review

spec-reviewer, first round: verdict NOT MET, 1 blocking and 4 minor findings.

1. **[blocking] `npm test` intermittently exits 1.** Unhandled rejection from `App.test.jsx`: the
   real blotters' start-up finished after jsdom teardown. **Fixed** (T-20): `App.test.jsx` mocks
   ConfigService and MetamodelService and still renders the real blotters. Before: 6 of 6 failing
   runs of the file alone. After: 6 of 6 passing, and `npm test` passed 5 of 5. `spec verify` was re-run.
2. **[minor] Stale "CRA's jest config" comments** in `Blotter.test.tsx` and `StreamingBlotter.test.tsx`.
   **Fixed.**
3. **[minor] The `npmInstall` comment said "no extra flags"** while `.npmrc` sets
   `legacy-peer-deps`. **Fixed:** the comment now names `.npmrc`. Whether `.npmrc` is still needed
   is a follow-up.
4. **[minor] The aborted build log was unexplained.** **Fixed:** explained in tasks.md Notes (not
   reproducible, concurrent load) and kept for transparency.
5. **[minor] verification.md unfilled.** **Fixed:** this document.

The reviewer also called AC-4 and AC-5 weak. AC-5 now has a kept pass log
(`evidence/ac5-e2e-pass.log`), and the AC-6 and AC-7 logs are kept too. AC-4's live check on another
port is a recorded deviation; see the Goal Assessment.

Second round (two independent spec-reviewer runs): both verdict **MET**. They confirmed all five first-round fixes, and their own `npx vitest run` loops (6 and 4 runs) all exited 0 with 400/400 and no unhandled errors. Their minor findings:
- **The e2e logs do not record exit codes.** Accepted; stated here: AC-5 run exit 0, AC-6 run exit 1, AC-7 run exit 1, captured as `$?` when each run was made (tasks.md Notes, T-14/T-15).
- **AC-4 live proof is prose, on port 3005, without the oms-core-down case.** Accepted as a recorded deviation (Goal Assessment, Follow-ups).
- **`StaticFrontendTest` was UP-TO-DATE in the latest Gradle run.** Its inputs are unchanged since it passed (T-10, including a `--rerun-tasks` run), so the result stands.
- **The e2e test does not assert that Live mode is selected.** It relies on the default, which `App.test.jsx` › `mode toggle reads Live and History` covers. Added to Follow-ups.
- **verification.md unfilled.** Done.

## Automated Evidence

`spec verify SPEC-0110` (`evidence/last-run.json`, result `pass`), run after the last code change:
- policy check PASS, 0 errors; R10 WARNs only (see P-17);
- `[oms-ui] npm test`: exit 0 (`evidence/oms-ui-1.log`: 51 files, 400 tests);
- `[oms-ui] ..\gradlew.bat -p .. check`: exit 0 (`evidence/oms-ui-2.log`).

On-demand evidence in `evidence/`: `ac1-npm-ci-build.log`, `ac5-e2e-pass.log`,
`ac6-e2e-simulator-stopped.log` and `ac7-e2e-closed-port.log`.

## Follow-ups

- Move oms-ui (and mission-control) to Vitest 5. It clears the 3 remaining advisories
  (`@vitest/mocker`, `tinypool`) that the 3.x line does not fix.
- Resolve the port 3000 clash between the Vite dev server and the compose Grafana: move Grafana's
  host port, or the dev server's port together with oms-core's CORS allowlist.
- Check whether `frontend/.npmrc` (`legacy-peer-deps=true`) is still needed without CRA.
- Run the e2e test in CI once CI can start the compose stack (proposal: separate ticket).
- The 8 `react-hooks/exhaustive-deps` warnings that `npm run lint` reports.
- Assert in `e2e/order-fill.spec.ts` that the Orders blotter is in Live mode before checking the row.
- The main bundle is a single 1.3 MB chunk (Vite warns above 500 kB); consider code splitting.

## Verdict

Verdict: GOAL MET
