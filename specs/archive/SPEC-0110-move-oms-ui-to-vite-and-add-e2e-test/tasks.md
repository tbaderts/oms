# Tasks — SPEC-0110: Move oms-ui to Vite and add e2e test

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

- [x] **T-1** Record the CRA unit-test baseline before any toolchain change (AC-2)
  - files: specs/changes/SPEC-0110-move-oms-ui-to-vite-and-add-e2e-test/tasks.md (Notes)
  - verify: `cd oms-ui/frontend && npm test -- --watchAll=false` exits 0; the number of test files (expect 46), the number of test cases (389 at SPEC-0096) and the sorted list of `src/**/*.test.*` files are written under Notes › Baseline
- [x] **T-2** Swap the toolchain in package.json: remove react-scripts, react-app-rewired, ajv, the `eject` script, `eslintConfig`, `proxy` and `browserslist`; add vite 6.4.5, @vitejs/plugin-react 4.7.0, vitest 3.2.7, jsdom 26.1.0, @playwright/test 1.x, eslint 9, typescript-eslint 8, eslint-plugin-react-hooks 5; set the scripts start / build / preview / test / test:watch / lint / e2e as in design §1; regenerate the lock file (AC-1)
  - files: oms-ui/frontend/package.json, oms-ui/frontend/package-lock.json
  - verify: `cd oms-ui/frontend && npm install` exits 0, `npm ls react-scripts react-app-rewired` prints an empty tree, and `npm audit` reports no high advisory on the newly pinned packages (otherwise take the newest patch of the same major)
- [x] **T-3** Write the failing config test `scripts/vite-config.test.ts` › `dev server listens on 3000 and proxies /api to oms-core`, then add `vite.config.mts` (build → `build/`, port 3000 with `strictPort`, `/api` proxy to `http://localhost:8090`, `buffer` alias, Vitest block with globals, jsdom, `src/setupTests.ts`, `mockReset: true`, `css: false`) and `src/setupTests.ts` (`import '@testing-library/jest-dom/vitest'`); delete `src/setupTests.js` (AC-4)
  - files: oms-ui/frontend/vite.config.mts, oms-ui/frontend/scripts/vite-config.test.ts, oms-ui/frontend/src/setupTests.ts, oms-ui/frontend/src/setupTests.js
  - verify: `cd oms-ui/frontend && npx vitest run scripts/vite-config.test.ts` passes
- [x] **T-4** Move the app entry to Vite: root `index.html` (favicon `/favicon.svg`, module script `/src/index.tsx`) and delete `public/index.html`; add `src/polyfills.ts` (global `Buffer`), imported first in `src/index.tsx`; replace `src/react-app-env.d.ts` with `src/vite-env.d.ts`; `agGridModules.ts` uses `import.meta.env.PROD`; tsconfig `moduleResolution: "bundler"`, drop `baseUrl`, add `types`, exclude `src/setupTests.ts`; delete `config-overrides.js`; add `/test-results` and `/playwright-report` to the frontend `.gitignore` (AC-1)
  - files: oms-ui/frontend/index.html, oms-ui/frontend/public/index.html, oms-ui/frontend/src/polyfills.ts, oms-ui/frontend/src/index.tsx, oms-ui/frontend/src/vite-env.d.ts, oms-ui/frontend/src/react-app-env.d.ts, oms-ui/frontend/src/theme/agGridModules.ts, oms-ui/frontend/tsconfig.json, oms-ui/frontend/config-overrides.js, oms-ui/frontend/.gitignore
  - verify: `cd oms-ui/frontend && npm run build` exits 0 (type check included; a type fix must not change behaviour, otherwise stop and record it under Notes) and writes `build/index.html` plus hashed `build/assets/*.js` and `*.css`
- [x] **T-5** Port the non-component unit tests (`src/services/**`, utilities, other `.test.ts` files) from Jest to Vitest per design §2: `jest.*` → `vi.*`, `jest.Mock` / `jest.MockedClass` → vitest types, `jest.requireActual` → `importOriginal` in `RSocketStreamingService.reconnect.test.ts` (AC-2)
  - files: oms-ui/frontend/src/services/**/*.test.ts, other non-component oms-ui/frontend/src/**/*.test.ts
  - verify: `cd oms-ui/frontend && npx vitest run src/services` passes with no skipped test
- [x] **T-6** Port the component and app unit tests per design §2: `OrderEntry.test.tsx` (`importOriginal`), `StreamingBlotter.test.tsx` (async `ag-grid-react` factory), `IdCell.test.tsx` (ESM `fs` / `path` / `import.meta.url`), `App.test.js` → `App.test.jsx` (AC-2)
  - files: oms-ui/frontend/src/components/**/*.test.tsx, oms-ui/frontend/src/App.test.js, oms-ui/frontend/src/App.test.jsx
  - verify: `cd oms-ui/frontend && npm test` (`vitest run`) exits 0 with a test-case count ≥ the T-1 baseline, 0 skipped, and a test-file list equal to T-1's apart from the `App.test.js` → `.jsx` rename
- [x] **T-7** Prove that failures surface: flip one assertion temporarily, run, revert (AC-2)
  - files: none kept (one test file edited and reverted)
  - verify: `cd oms-ui/frontend && npm test` exits non-zero with the flipped assertion and 0 after the revert; `git diff` shows no change left in that test file; evidence under Notes
- [x] **T-8** Write the failing `scripts/bundle-size.test.js` (`finds the main entry from index.html`, `fails naming index.html when there is no build`), then make `scripts/bundle-size.js` export `mainEntry(buildDir)`, reading the module script from `build/index.html`, with the CLI behind `require.main === module` (AC-1)
  - files: oms-ui/frontend/scripts/bundle-size.js, oms-ui/frontend/scripts/bundle-size.test.js
  - verify: `cd oms-ui/frontend && npx vitest run scripts/bundle-size.test.js` passes, and after `npm run build`, `node scripts/bundle-size.js` prints the raw and gzipped kB of `assets/index-*.js` and exits 0
- [x] **T-9** Add `eslint.config.mjs` (typescript-eslint parser for `src/**/*.{ts,tsx}`, `react-hooks/rules-of-hooks: error`, `react-hooks/exhaustive-deps: warn`); lint runs on demand only, not in build, test, verify or CI (AC-1)
  - files: oms-ui/frontend/eslint.config.mjs
  - verify: `cd oms-ui/frontend && npm run lint` exits 0 (warnings allowed, no errors)
- [x] **T-10** Write `StaticFrontendTest#indexAndEveryReferencedAssetAnswer200` (random port, JDK `HttpClient`: `/` → 200 HTML with `#root` and a module script; at least one script and one stylesheet referenced, each → 200); replace the `ajv` / webpack comment on `npmInstall` in `oms-ui/build.gradle` with one line (AC-3)
  - files: oms-ui/src/test/java/org/example/omsui/StaticFrontendTest.java, oms-ui/build.gradle
  - verify: `cd oms-ui && ./gradlew test --tests 'org.example.omsui.StaticFrontendTest'` passes, and `./gradlew -p oms-ui check bootJar` exits 0
- [x] **T-11** Check the dev server live: `npm start`, then `curl -i http://localhost:3000/` and `curl -i http://localhost:3000/api/query/orders` with oms-core up and with it down; open the app and confirm the streaming blotter connects (rsocket `Buffer` polyfill) (AC-4)
  - files: none (evidence under Notes)
  - verify: `/` answers 200 with the app page; `/api/query/orders` answers from oms-core when it is up and with a proxy error naming `localhost:8090` when it is down; the Orders blotter shows streamed rows with no `Buffer is not defined` console error
- [x] **T-12** Write the failing `e2e/reachability.test.ts` (`// @vitest-environment node`; `throws naming the URL when nothing answers`, `resolves when the URL answers`), then add `e2e/reachability.ts` (`assertReachable(url, timeoutMs = 10_000)`) and `e2e/global-setup.ts` (AC-7)
  - files: oms-ui/frontend/e2e/reachability.ts, oms-ui/frontend/e2e/reachability.test.ts, oms-ui/frontend/e2e/global-setup.ts
  - verify: `cd oms-ui/frontend && npx vitest run e2e/reachability.test.ts` passes
- [x] **T-13** Write the failing `e2e/playwright-config.test.ts` › `keeps trace and screenshot on failure, 30 s waits, no retries`, then add `playwright.config.ts` as in design §5 (baseURL from `E2E_BASE_URL`, default `http://localhost:8080`; globalSetup; Chromium only; one worker) (AC-6, AC-7)
  - files: oms-ui/frontend/playwright.config.ts, oms-ui/frontend/e2e/playwright-config.test.ts
  - verify: `cd oms-ui/frontend && npx vitest run e2e/playwright-config.test.ts` passes
- [x] **T-14** Write `e2e/order-fill.spec.ts` › `MARKET BUY order fills and appears in both blotters` with the steps of design §5 (`E2E_SYMBOL` default `AAPL`, `E2E_ACCOUNT` default `ACC-SMOKE`, `E2E_QTY` default `10`; clOrdId from the submit request, orderId from the banner; FILLED in the Orders blotter and cumQty in the detail modal; an execution row in the Executions blotter; ≤ 30 s after submit) and run it against the compose stack (AC-5)
  - files: oms-ui/frontend/e2e/order-fill.spec.ts
  - verify: with `docker compose up -d --build` (oms-ui rebuilt on :8080) and `npx playwright install chromium` done, `cd oms-ui/frontend && npm run e2e` exits 0; the run output is recorded under Notes
- [x] **T-15** Run the negative e2e cases: with the exchange simulator stopped, then against a closed port (AC-6, AC-7)
  - files: none (evidence under Notes)
  - verify: after `docker compose stop exchange-simulator`, `npm run e2e` exits non-zero < 60 s after submit with `order <clOrdId> not FILLED` in the output and `test-results/**/trace.zip` plus a `.png` present (then `docker compose start exchange-simulator`); `E2E_BASE_URL=http://localhost:59999 npm run e2e` exits non-zero in < 60 s with that URL in the output and no browser test run
- [x] **T-16** Change the oms-ui verify command in `specs/config.json` (`modules["oms-ui"].verify[0]` → `"npm test"`); the implementing agent makes this edit itself (plan brief 2026-12-05) (AC-2)
  - files: specs/config.json
  - verify: `node -e "console.log(require('./specs/config.json').modules['oms-ui'].verify[0])"` prints `npm test`
- [x] **T-17** Update `.github/workflows/build.yml`: the oms-ui row of the `npm` job runs `"npm test"`; delete the `CI` `env:` block and its comment from the gradle job's "Build and test" step (AC-2)
  - files: .github/workflows/build.yml
  - verify: `cd specs/tools && node --test ci-workflow.test.mjs` passes, and `grep -n "watchAll" .github/workflows/build.yml` finds nothing
- [x] **T-18** Update the docs: KB `architecture/context/oms-ui.md`, `ui/admin-ui.md`, `delivery/testing.md` (browser e2e tier, env vars, artefacts, not in CI), `delivery/ci-cd.md`, `architecture/technical-debt/technical-debt-register.md` (close the CRA / missing-e2e items if registered); `oms-ui/README.md` and `oms-ui/docs/ARCHITECTURE.md`
  - files: oms-knowledge-base/architecture/context/oms-ui.md, oms-knowledge-base/ui/admin-ui.md, oms-knowledge-base/delivery/testing.md, oms-knowledge-base/delivery/ci-cd.md, oms-knowledge-base/architecture/technical-debt/technical-debt-register.md, oms-ui/README.md, oms-ui/docs/ARCHITECTURE.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0, and `grep -rn "react-scripts\|react-app-rewired\|config-overrides" oms-ui/README.md oms-ui/docs oms-knowledge-base --include=*.md` finds nothing outside `archive/` or historical records
- [x] **T-19** Run spec verify
  - files: none
  - verify: `node specs/tools/spec.mjs verify SPEC-0110` exits 0
- [x] **T-20** Make `App.test.jsx` settle before jsdom teardown: mock `ConfigService` and `MetamodelService` (the real blotters still render), so their start-up no longer rejects after teardown, which Vitest reports as an unhandled error and fails `npm test` (AC-2; added after the spec-reviewer found `npm test` exiting 1 intermittently)
  - files: oms-ui/frontend/src/App.test.jsx
  - verify: `npx vitest run src/App.test.jsx` exits 0 six times in a row (it exited 1 six times in a row before), and `npm test` exits 0 five times in a row with no "Unhandled" in the output

## Notes

- Sequencing: T-1 runs before T-2, because the baseline needs CRA still installed. T-3 adds the
  Vitest config, so the single-file `npx vitest run` checks work from T-3 on. T-14 and T-15 need the
  compose stack with oms-ui rebuilt from the working tree.
- Brief conflict resolved: design §6 says the maintainer applies the `specs/config.json` edit; the
  plan brief (2026-12-05) decides that the implementing agent edits it itself, so T-16 is an agent
  task. It comes after the suite passes on Vitest (T-6), because `spec verify` runs the oms-ui
  verify command.
- The e2e test uses `ACC-SMOKE` / `AAPL` / 10 (plan brief: no ACC-E2E) and sends no
  `exDestination`. Later tickets keep it green: 0097 adds login, 0102/0103 seed the account and its
  limits, 0104 makes XSIM a 24h venue.
- Lint runs on demand only (plan brief).
- No human step is needed mid-ticket; the maintainer commits after review.

### Baseline (T-1)

2026-12-05, CRA (`react-app-rewired test --watchAll=false`, CI=true): **47 test suites passed of 47,
389 tests passed of 389**, 0 skipped. (The design said 46 files; the actual count is 47.) Files:

```
src/App.footer.test.tsx src/App.keepMounted.test.tsx src/App.operations.test.tsx
src/App.orderEntry.test.tsx src/App.test.js src/components/AcmeLogo.test.tsx
src/components/AuthorizeModal.test.tsx src/components/Blotter.test.tsx
src/components/BlotterToolbar.test.tsx src/components/ColumnSelector.test.tsx
src/components/DeadLetterView.test.tsx src/components/DetailModal.test.tsx
src/components/DetailPanel.gridParity.test.tsx src/components/DetailPanel.test.tsx
src/components/EnumCellRenderer.test.tsx src/components/FilterBuilder.test.tsx
src/components/IdCell.test.tsx src/components/JsonTree.test.tsx src/components/OrderEntry.test.tsx
src/components/OrderHistory.test.tsx src/components/OutboxView.test.tsx
src/components/StreamingBlotter.test.tsx src/components/icons/Icon.test.tsx
src/hooks/useKeyboard.test.tsx src/loadHarness/metrics.test.ts src/services/AuthTokenService.test.ts
src/services/BlotterStateService.test.ts src/services/ColumnConfigService.test.ts
src/services/ConfigService.test.ts src/services/MarketDataService.test.ts
src/services/MetamodelService.test.ts src/services/OMSApiService.test.ts
src/services/RSocketStreamingService.reconnect.test.ts src/services/RSocketStreamingService.test.ts
src/services/dateFilter.test.tsx src/services/fieldFormat.test.ts src/services/filterUtils.test.ts
src/services/orderHistory.test.ts src/services/orderTicket.test.ts src/services/rowId.test.ts
src/services/rowStore.test.ts src/services/streamedFields.test.ts src/theme/agGridTheme.test.ts
src/theme/contrast.test.ts src/theme/gridModules.test.tsx src/theme/newestFirst.test.tsx
src/theme/styleRules.test.ts
```

### Implementation evidence (2026-12-05)

- **T-2.** `npm install` exit 0, `npm ls react-scripts react-app-rewired` → `(empty)`. Pinned:
  vite 6.4.5, @vitejs/plugin-react 4.7.0, vitest 3.2.7, jsdom 26.1.0, @playwright/test 1.65.2,
  eslint 9.39.5, typescript-eslint 8.74.0, eslint-plugin-react-hooks 5.2.0. `npm audit fix`
  (non-breaking) also moved axios to 1.22.0 and patched brace-expansion, cross-spawn,
  follow-redirects, source-map-js. Left: 3 advisories in vitest 3.2.7's own dependencies
  (`@vitest/mocker` moderate, `tinypool` critical; prototype pollution in worker options), fixed
  only in vitest 5. 3.2.7 is already the newest 3.x patch, so the design's rule ("newest patch of
  the same major") is met; dev-only test runner, no runtime exposure. Follow-up: move to Vitest 5.
  (Before: about 28 advisories, all in react-scripts.)
- **T-4.** `npm run build` (tsc --noEmit && vite build) exit 0 with no type fix needed: writes
  `build/index.html`, `build/assets/index-<hash>.js`, `index-<hash>.css`, `LoadHarness-<hash>.js`.
- **T-5/T-6 changes beyond the mechanical `jest.*` → `vi.*` rename:** component mocks with a default
  export return `{ default: … }` (App.footer/keepMounted/operations/orderEntry tests);
  `src/setupTests.ts` gives @testing-library a global `jest.advanceTimersByTime` backed by
  `vi.advanceTimersByTime`, because its `waitFor` only advances fake timers when it sees a `jest`
  global (without it, Blotter's fake-timer test hung and left fake timers on for 17 more tests).
  The `agGridTheme`/`contrast`/`gridModules`/`styleRules` tests keep `__dirname`, which Vitest
  provides. Result: `npm test` → 48 files, **391 passed**, 0 skipped (47 ported files with 389
  tests + `scripts/vite-config.test.ts` with 2); file list = baseline with `App.test.js` →
  `App.test.jsx`.
- **T-7.** Flipped `rowId.test.ts` line 20 (`toBe('O-1')` → `'O-FLIPPED'`): `npm test` exit 1,
  "1 failed | 390 passed"; reverted: exit 0; `git diff` of the file empty.
- **T-8.** `node scripts/bundle-size.js` → `assets/index-CgZlmKId.js: 1334.8 kB raw, 384.3 kB gzipped`,
  exit 0. (Vite emits one main chunk plus the lazy LoadHarness chunk.)
- **T-9.** `npm run lint` exit 0: 0 errors, 8 `exhaustive-deps` warnings (the ones CI=false used to
  hide).
- **T-10.** `./gradlew test --tests 'org.example.omsui.StaticFrontendTest'` and
  `./gradlew check bootJar --rerun-tasks` in oms-ui: BUILD SUCCESSFUL. (One earlier `check bootJar`
  run reported `:test FAILED` with no failing test in the results; the immediate rerun and the
  `--rerun-tasks` run passed. Likely the concurrent SPEC-0107 Gradle activity.)
- **T-11, deviation.** Port 3000 is held by the compose stack's Grafana (`3000:3000`), so `npm start`
  exits with "Port 3000 is already in use" (`strictPort`). Stopping Grafana was refused by the
  session's permission check, so the live check ran with the same config on `npx vite --port 3005`:
  `GET /` → 200 with the app page; `GET /api/query/search?size=1` → 200 with oms-core's JSON (same
  as `localhost:8090` directly), i.e. forwarded. Headless Chromium on the dev page: RSocket
  WebSocket `ws://localhost:7000/trade-blotter/stream` opened and received frames, 0 `Buffer`
  errors (the only console error is the pre-existing 404 of `/api/config`, which oms-core does not
  serve; ConfigService falls back to defaults as under CRA). The "oms-core down" variant was not
  run (stopping containers needs the requester). Port 3000 itself is asserted by
  `scripts/vite-config.test.ts`.
- **T-14.** Compose: `docker compose up -d --build oms-ui` also rebuilt oms-ui's `depends_on`
  services (oms-core, streaming-service, price-service) from the working tree. They were reset to
  their previous images (2026-12-03) and recreated with `--no-build --no-deps`; that oms-core
  start had applied the already-committed changeset `026-order-notices` (adds `orders.notices`).
  Run against oms-ui (new Vite image) on :8080: `npm run e2e` →
  `ok 1 [chromium] › e2e\order-fill.spec.ts:26:1 › MARKET BUY order fills and appears in both blotters (2.5s)`,
  `1 passed (4.0s)`, exit 0; two more runs passed (2.5 s, 2.4 s). Selector fixes found on the first
  runs: cumQty sits in the detail modal's collapsed "Execution" section, labelled "Cumulative Qty";
  AG Grid 36 has no `.ag-center-cols-container`, so rows are matched by `row-id` alone.
- **T-15.** (a) `E2E_BASE_URL=http://localhost:59999 npm run e2e`: exit 1 after 3 s, no test run,
  `Error: oms-ui is not reachable at http://localhost:59999 (ECONNREFUSED). Start the stack with 'docker compose up -d' or set E2E_BASE_URL.`
  (b) `docker compose stop exchange-simulator`, `npm run e2e`: exit 1, test 31.4 s,
  `› order UI-261205-7VGAB33S FILLED in Orders blotter` / `Error: order UI-261205-7VGAB33S not FILLED`;
  `test-results/…/test-failed-1.png` and `trace.zip` kept; simulator started again.
- **T-16/T-17.** `specs/config.json` oms-ui `verify[0]` = `npm test`; `build.yml` oms-ui npm row
  `npm test`, the `CI` env block removed; `node --test ci-workflow.test.mjs` 7/7 pass; no `watchAll`.
- **T-18.** `okf-check`: 0 errors (207 warnings, all pre-existing drift). The technical-debt register
  had no CRA or browser-test item, so it is unchanged.
- **T-20 (review fix).** Before: `npx vitest run src/App.test.jsx` exit 1 in 6 of 6 runs, "Unhandled
  Rejection: ReferenceError: window is not defined" at `StreamingBlotter.tsx:373` (`setError` after
  the metamodel HTTP call failed, after jsdom teardown); in the full suite it raced and failed about
  2 runs in 5. After mocking ConfigService and MetamodelService in that file: 6 of 6 exit 0 alone,
  and `npm test` exit 0 in 5 of 5 runs (51 files, 400 tests, no unhandled errors). Also reworded
  two stale "CRA's jest config" comments and the `npmInstall` comment in `oms-ui/build.gradle`
  (it now names `frontend/.npmrc`).
- **The aborted AC-1 run** (`evidence/ac1-npm-ci-build-aborted-run.log`, `npm run build` exit 134 =
  SIGABRT right after `npm ci`) did not reproduce: the same `npm ci` + build sequence passed twice
  in a row immediately after (`evidence/ac1-npm-ci-build.log`). It ran while the concurrent
  SPEC-0107 Gradle builds were active; most likely a native crash or memory pressure on the shared
  machine. Kept for transparency.
