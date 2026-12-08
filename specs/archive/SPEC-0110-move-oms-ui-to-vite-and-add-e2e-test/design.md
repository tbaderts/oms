# Design — SPEC-0110: Move oms-ui to Vite and add e2e test

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

**Batch position.** SPEC-0110 runs in its own lane, early and in parallel with the oms-core lane
(batch brief 2026-12-05). It touches only `oms-ui` plus two config files, so it is designed against
today's code. SPEC-0097, 0098, 0103 and 0104 land later and keep the e2e journey green (see
"Assumptions about later tickets").

**Today's toolchain** (`oms-ui/frontend`):
- `package.json`: scripts `start` / `build` / `test` = `react-app-rewired start|build|test`, `eject`;
  dependencies `react-scripts ^5.0.1`, `react-app-rewired ^2.2.1`; devDependency `ajv ^8.8.2`, which
  exists only to fix CRA's `ajv-keywords` peer resolution (see the `npmInstall` comment in
  `oms-ui/build.gradle`); an `eslintConfig` block extending `react-app` and `react-app/jest`; a
  `browserslist` block; `"proxy": "http://localhost:8090"`. No `"type"` field, so `.js` files are CommonJS.
- `config-overrides.js`: webpack `resolve.fallback` (`buffer` → `buffer/`, `stream: false`,
  `util: false`) and a `ProvidePlugin({ Buffer: ['buffer','Buffer'] })` for the rsocket libraries.
  `rsocket-core/build/LiteBuffer.js` guards its use of `global` (`typeof global !== 'undefined'`)
  and otherwise takes `Buffer` from `require('buffer')`. `src/services/RSocketStreamingService.ts`
  imports `{ Buffer } from 'buffer'` itself.
- `public/index.html` (CRA template, `%PUBLIC_URL%/favicon.svg`), `public/favicon.svg`;
  `src/index.tsx` is the entry; `src/react-app-env.d.ts` (`/// <reference types="react-scripts" />`,
  `*.scss` / `*.css` module declarations); `src/setupTests.js` imports `@testing-library/jest-dom`
  (v7.0.1, which ships `@testing-library/jest-dom/vitest`).
- `src/theme/agGridModules.ts` is the only production use of `process.env` (`NODE_ENV === 'production'`).
- `tsconfig.json`: `moduleResolution: "node"`, `baseUrl: "src"` (no import relies on it; all imports
  are relative), `noEmit`, test files excluded. TypeScript is 6.0.3. CRA type-checks during
  `build` (fork-ts-checker) and lints (ESLint `react-app`).
- Unit tests: 46 test files, all `src/**/*.test.{ts,tsx,js}` in jsdom. Jest APIs used (counts):
  `jest.mock` 62, `jest.fn` 44, `jest.spyOn` 6, `jest.Mock` 5, `jest.MockedClass` 1,
  `jest.requireActual` 2 (`OrderEntry.test.tsx`, `RSocketStreamingService.reconnect.test.ts`),
  `jest.useFakeTimers` / `useRealTimers` / `advanceTimersByTime` / `clearAllMocks` /
  `restoreAllMocks` 2 each. `require(...)` inside tests: `IdCell.test.tsx` (`fs`, `path`, `__dirname`
  to read `IdCell.scss`) and `StreamingBlotter.test.tsx` (`require('react')` inside the
  `ag-grid-react` mock factory). `src/App.test.js` contains JSX in a `.js` file. CRA's Jest preset
  sets `resetMocks: true`. SPEC-0096's verification recorded 389 tests.
- `scripts/bundle-size.js` (SPEC-0060, CommonJS) looks for `build/static/js/main.<hex>.js` and prints
  raw and gzipped kB.
- `oms-ui/build.gradle`: node-gradle plugin (Node 22.20.0, npm 10.9.3); `buildReact` runs
  `npm run build` in `frontend`; `copyReactBuild` copies `frontend/build` into
  `build/resources/main/static`; `processResources` depends on it. `Dockerfile` runs
  `./gradlew bootJar`. `WebConfig` forwards `/` and extension-less single-segment paths to
  `/index.html`. Static files are served by Spring Boot's default static handler.
- `OmsUiApplicationTests` is the only Spring Boot test that boots the context.

**The e2e journey through today's UI.** `App.tsx` defaults to streaming mode. The Order Entry tab
(`components/OrderEntry.tsx`) has labelled inputs (`<label htmlFor="oe-<field>">`): Symbol, Side,
Order type, Quantity, Account, … and a "Submit order" button. The UI generates the `clOrdId`
itself (`services/orderTicket.ts` → `UI-yymmdd-<crockford>`); it is not an input. Submitting POSTs
`OrderCreateCmd` to `<apiBaseUrl>/api/command/execute` (`OMSApiService.createOrder`); on success a
`role="status"` banner reads `Order <orderId> created` with a "View in Orders" button. The streaming
blotter is AG Grid with `getRowId` = `rowIdOf` (`services/rowId.ts`): Order rows have
`row-id="<orderId>"`, Execution rows `row-id="<orderId>|<execId>"`, newest first. Default Order
columns (oms-core `MetamodelService`) include `orderId`, `clOrdId`, `orderQty`, `state` but not
`cumQty`; double-clicking a row opens `DetailModal`, which lists every field as `.field-row`
(`.field-label` / `.field-value`). The smoke scripts (`lgtm-smoke-test.ps1`,
`query-service-smoke-test.ps1`) send MARKET BUY 10 `AAPL` for account `ACC-SMOKE`, which the
simulator fills.

**Closest examples.** `mission-control` (Vite 6.4.5, `@vitejs/plugin-react` 4.7.0, Vitest 3.2.7,
jsdom 26.1.0, `vite.config.ts` with `server.proxy`, `vitest.config.ts` with `globals`, `setupFiles`);
its `npm run e2e` script is the precedent for an on-demand e2e run.

**Read:** proposal; `specs/policies/architecture-policies.md`; `specs/project.md`;
`oms-knowledge-base/delivery/testing.md`, `delivery/ci-cd.md`, `architecture/context/oms-ui.md`,
`ui/admin-ui.md`; `.github/workflows/build.yml`; `specs/config.json`; `oms-ui/README.md`,
`oms-ui/docs/ARCHITECTURE.md`; batch brief.

## Approach

Replace CRA with Vite + Vitest in place, keep every npm script name and the `build/` output
directory, then add Playwright with one spec. Nothing outside `oms-ui` changes except
`specs/config.json` and `.github/workflows/build.yml`.

```mermaid
flowchart LR
  subgraph frontend[oms-ui/frontend]
    IDX[index.html at root] --> ENTRY[src/index.tsx<br/>imports ./polyfills first]
    VC[vite.config.mts<br/>build→build/, port 3000,<br/>proxy /api→:8090, alias buffer, vitest]
    PW[playwright.config.ts + e2e/order-fill.spec.ts]
  end
  npm_build[npm run build = tsc --noEmit && vite build] --> OUT[build/index.html + build/assets/*]
  OUT --> G[Gradle copyReactBuild → static/] --> JAR[bootJar] --> T[StaticFrontendTest]
  PW -- E2E_BASE_URL :8080 --> UI[compose oms-ui] --> CORE[oms-core] --> K[Kafka/simulator] --> SS[streaming-service] --> UI
```

### 1. Vite build and dev server (proposal bullets 1–3)

Files in `oms-ui/frontend`:
- **`vite.config.mts`** (`.mts` so it loads as ESM while `package.json` stays CommonJS, which keeps
  `scripts/bundle-size.js` runnable with `node`):
  ```ts
  import { defineConfig } from 'vitest/config';
  import react from '@vitejs/plugin-react';

  export default defineConfig({
    plugins: [react()],
    base: '/',
    resolve: { alias: { buffer: 'buffer/' } },      // the npm package, not Node's built-in
    server: {
      port: 3000,
      strictPort: true,
      proxy: { '/api': { target: 'http://localhost:8090', changeOrigin: true } },
    },
    build: { outDir: 'build', emptyOutDir: true, sourcemap: true },
    test: {
      globals: true,
      environment: 'jsdom',
      setupFiles: ['src/setupTests.ts'],
      include: ['src/**/*.test.{js,jsx,ts,tsx}', 'scripts/**/*.test.{js,ts}', 'e2e/**/*.test.ts'],
      mockReset: true,                               // CRA's Jest preset had resetMocks: true
      css: false,
    },
  });
  ```
  One file for build and tests (no separate `vitest.config`), unlike mission-control, which needs two
  because its server and UI differ.
- **`index.html`** moves from `public/` to the frontend root (Vite's entry). Same head; the favicon
  becomes `href="/favicon.svg"`; the body gets `<script type="module" src="/src/index.tsx"></script>`.
  `public/index.html` is deleted; `public/favicon.svg` stays and is copied to `build/` as-is.
- **`src/polyfills.ts`**: `import { Buffer } from 'buffer'; (globalThis as any).Buffer ??= Buffer;`.
  `src/index.tsx` imports `./polyfills` as its first import (ES modules evaluate in import order, so
  it runs before the rsocket modules). Together with the `buffer` alias this replaces both parts of
  `config-overrides.js`. `stream` / `util` need nothing: Vite substitutes an empty browser stub for
  Node built-ins. No `define: { global }` is needed, because rsocket guards `global`.
- **`src/vite-env.d.ts`** replaces `src/react-app-env.d.ts`: `/// <reference types="vite/client" />`
  (which declares `*.css` / `*.scss` modules).
- **`src/theme/agGridModules.ts`**: `process.env.NODE_ENV === 'production'` → `import.meta.env.PROD`.
- **`tsconfig.json`**: `moduleResolution: "bundler"` (node10 resolution is deprecated in TS 6),
  drop `baseUrl` (deprecated in TS 6, unused), add `"types": ["vite/client", "vitest/globals",
  "@testing-library/jest-dom"]`, exclude `src/setupTests.ts` instead of `.js`. Everything else stays.
- **`package.json`**:
  - scripts: `"start": "vite"`, `"build": "tsc --noEmit -p tsconfig.json && vite build"` (keeps the
    type check CRA did during build), `"preview": "vite preview --port 3000"`, `"test": "vitest run"`,
    `"test:watch": "vitest"`, `"lint": "eslint src"`, `"e2e": "playwright test"`; remove `eject`.
  - remove `react-scripts`, `react-app-rewired`, `ajv`, the `eslintConfig` block, the `proxy` field
    and the `browserslist` block (Vite's default targets are baseline-widely-available browsers, which
    the trading desk's evergreen Chrome/Edge meet).
  - add devDependencies (exact versions follow mission-control where it has the package): `vite`
    6.4.5, `@vitejs/plugin-react` 4.7.0, `vitest` 3.2.7, `jsdom` 26.1.0, `@playwright/test` (current
    1.x), `eslint` 9, `typescript-eslint` 8, `eslint-plugin-react-hooks` 5. If `npm audit` reports a
    high advisory on one of these pinned versions at implementation time, take the newest patch of the
    same major.
  - `package-lock.json` is regenerated (`npm install`), so `npm ci` works (AC-1).
- **`eslint.config.mjs`**: flat config replacing `eslintConfig: react-app` — `typescript-eslint`
  parser for `src/**/*.{ts,tsx}`, `react-hooks/rules-of-hooks: error`,
  `react-hooks/exhaustive-deps: warn`. `npm run lint` is on demand; it is not part of `build`,
  `npm test` or CI (lint warnings no longer fail any build, which is why `CI=false` can go).
- **Deleted:** `config-overrides.js`, `public/index.html`, `src/react-app-env.d.ts`.
- **`.gitignore`** (frontend): add `/test-results`, `/playwright-report`.

### 2. Unit tests ported to Vitest (proposal bullet 1, AC-2)

Mechanical port, test logic unchanged, no test deleted or skipped:
- `jest.fn|mock|spyOn|useFakeTimers|useRealTimers|advanceTimersByTime|clearAllMocks|restoreAllMocks`
  → `vi.*` (`vi` is global with `globals: true`; files may also `import { vi } from 'vitest'`).
- `jest.Mock` → `Mock`, `jest.MockedClass<T>` → `MockedClass<T>` (type imports from `vitest`).
- `jest.mock(p, () => ({ ...jest.requireActual(p), x }))` →
  `vi.mock(p, async (importOriginal) => ({ ...(await importOriginal<typeof import(p)>()), x }))`
  (`OrderEntry.test.tsx`, `RSocketStreamingService.reconnect.test.ts`).
- `StreamingBlotter.test.tsx`: the `ag-grid-react` factory becomes
  `vi.mock('ag-grid-react', async () => { const mockReact = await import('react'); return {...}; })`.
  Outer `mock*` variables stay; they are read only when the mocked component renders. Use
  `vi.hoisted` if one is read during the factory itself.
- `IdCell.test.tsx`: `import fs from 'node:fs'` / `import path from 'node:path'` at the top;
  `__dirname` → `path.dirname(fileURLToPath(import.meta.url))`.
- `src/App.test.js` → `src/App.test.jsx` (Vite's esbuild does not parse JSX in `.js`); `src/setupTests.js`
  → `src/setupTests.ts` containing `import '@testing-library/jest-dom/vitest';`.
- Before porting, record the CRA baseline: `npm test -- --watchAll=false` → test files and test count
  (verification evidence; 389 at SPEC-0096).

### 3. Bundle-size report (proposal bullet 4)

`scripts/bundle-size.js` stays CommonJS and keeps its command line. It exports
`mainEntry(buildDir)`: read `build/index.html`, take the `src` of the
`<script type="module" … src="/assets/….js">` tag (the main entry), and return its path. The CLI
(`if (require.main === module)`) prints `<file>: <raw> kB raw, <gzipped> kB gzipped` and exits 0, or
prints `No main entry script in <dir>/index.html; run npm run build first.` and exits 1.

### 4. Gradle, Docker, Spring Boot (proposal bullet 3, AC-3)

No task changes: `buildReact` still runs `npm run build` and `copyReactBuild` still copies
`frontend/build`. Only the `npmInstall` comment about `ajv`/webpack is replaced by one line saying
plain `npm install` is used. The `Dockerfile` and `WebConfig` are unchanged: Vite's `index.html`
references `/assets/index-<hash>.js` and `.css`, served by the default static handler (paths
contain a dot, so `WebConfig` does not forward them). New test
`oms-ui/src/test/java/org/example/omsui/StaticFrontendTest.java`:
`@SpringBootTest(webEnvironment = RANDOM_PORT)`, `@LocalServerPort`, JDK `java.net.http.HttpClient`
(no new test dependency). It requests `/`, asserts 200, `text/html`, `<div id="root">` and a
`<script type="module"` tag, extracts every `<script … src="…">` and `<link rel="stylesheet" …
href="…">` URL, asserts at least one of each, and requests each, asserting 200. The classpath
has the build because `processResources` depends on `copyReactBuild`.

### 5. Playwright e2e test (proposal bullet 6, AC-5..AC-7)

Files in `oms-ui/frontend`:
- **`playwright.config.ts`**:
  ```ts
  import { defineConfig, devices } from '@playwright/test';
  export const baseURL = process.env.E2E_BASE_URL ?? 'http://localhost:8080';
  export default defineConfig({
    testDir: './e2e',
    testMatch: '**/*.spec.ts',
    globalSetup: './e2e/global-setup.ts',
    timeout: 90_000,                  // whole test incl. page load; each wait below is 30 s
    expect: { timeout: 30_000 },
    retries: 0,
    workers: 1,
    reporter: [['list'], ['html', { open: 'never' }]],
    use: { baseURL, trace: 'retain-on-failure', screenshot: 'only-on-failure' },
    projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
  });
  ```
- **`e2e/reachability.ts`**: `export async function assertReachable(url: string, timeoutMs = 10_000)`
  — `fetch(url, { signal: AbortSignal.timeout(timeoutMs) })`; any network error or timeout throws
  `Error("oms-ui is not reachable at <url> (<cause>). Start the stack with 'docker compose up -d' or set E2E_BASE_URL.")`.
  A non-2xx answer throws the same with the status. **`e2e/global-setup.ts`** calls it with
  `baseURL`. A thrown `globalSetup` makes `playwright test` exit 1 before any browser opens (AC-7).
- **`e2e/order-fill.spec.ts`**, one test `MARKET BUY order fills and appears in both blotters`.
  Constants overridable by env: `E2E_SYMBOL` (default `AAPL`), `E2E_ACCOUNT` (default `ACC-SMOKE`),
  `E2E_QTY` (default `10`) — the same symbol, account and quantity as the smoke scripts, so the
  reference-data, limits and session work of later tickets covers the e2e test too. Steps, each a
  `test.step` whose title names it:
  1. `open the UI`: `page.goto('/')`; click the `Order Entry` tab.
  2. `enter the order`: fill `#oe-symbol`, select `#oe-side` = BUY, `#oe-ordType` = MARKET,
     fill `#oe-orderQty`, `#oe-account`. (TIF stays DAY, no destination, so it is a market order to
     the default venue.)
  3. `submit`: `const req = page.waitForRequest(r => r.method() === 'POST' &&
     r.url().endsWith('/api/command/execute'))`; click `Submit order`; read `clOrdId` from
     `(await req).postDataJSON().order.clOrdId` and assert it matches `^UI-` (the UI generated a
     unique id); wait for `getByRole('status')` with text `/Order (\S+) created/` and capture the
     `orderId`. Record `submittedAt = Date.now()`.
  4. `order <clOrdId> FILLED in Orders blotter`: click `View in Orders`; row locator
     `.ag-center-cols-container .ag-row[row-id="<orderId>"]`;
     `expect(row.locator('[col-id="clOrdId"]'), 'order <clOrdId> not in Orders blotter').toHaveText(clOrdId)`;
     `expect(row.locator('[col-id="state"]'), 'order <clOrdId> not FILLED').toHaveText(/FILLED/i)`.
     Then double-click the row and assert the `DetailModal` `.field-row` whose label is the cumQty
     label has value equal to the quantity (`'order <clOrdId> cumQty not <qty>'`); close it. The
     detail view is used because `cumQty` is not a default column and a fresh browser context has no
     saved column choice.
  5. `execution for order <clOrdId> in Executions blotter`: click the `Executions` tab;
     `expect(page.locator('.ag-center-cols-container .ag-row[row-id^="<orderId>|"]').first(),
     'no execution for order <clOrdId>').toBeVisible()`.
  6. Assert `Date.now() - submittedAt <= 30_000` (`'order <clOrdId> took longer than 30 s to fill'`).
  The 30 s expect timeout means the fill step fails ~30 s after submitting, inside AC-6's 60 s; the
  custom messages and step titles name the failing step; Playwright keeps the screenshot and
  `trace.zip` under `test-results/` and exits 1.
- Run: `npx playwright install chromium` once, then `npm run e2e` (with `E2E_BASE_URL` to target
  another host). Not part of `npm test`, verify or CI (proposal).

### 6. Config and workflow edits (part of this ticket's plan)

- `specs/config.json` → `modules["oms-ui"].verify[0]`: `"npm test -- --watchAll=false --passWithNoTests"`
  → `"npm test"`. Per the proposal the maintainer applies this edit (agents are blocked from
  `specs/config.json`); the plan makes it a task for the maintainer, done after the ported suite
  passes.
- `.github/workflows/build.yml`:
  - `npm` job, oms-ui row: `run: "npm test -- --watchAll=false --passWithNoTests"` → `run: "npm test"`.
  - `gradle` job: delete the `env:` block of "Build and test" (the `CI: … 'false' …` expression and
    its two-line comment); GitHub's default `CI=true` then applies to oms-ui as to the others.
  - `specs/tools/ci-workflow.test.mjs` needs no change (it checks a job per module, not commands);
    run it after the edit.

### Assumptions about later tickets

- **SPEC-0097** (authentication) adds a login step to `e2e/order-fill.spec.ts`, before step 1 or as a
  Playwright `storageState` setup, and supplies the token/user to it; this design keeps the spec a
  single flow with step titles so that insert is local.
- **SPEC-0098**: the e2e user is a trader; the simulator gets its venue role (0098's concern).
- **SPEC-0102 / 0103**: seed data and limits must cover `AAPL` and `ACC-SMOKE` (already required for
  the smoke scripts); quantity 10.
- **SPEC-0104**: the order has no `exDestination`, so it uses the default venue; 0104 keeps that
  venue's session open whenever the compose stack runs.

## Contract Changes

None — no OpenAPI, Avro or message change. The UI calls the same `/api/command/execute`, query and
RSocket endpoints. Developer tooling only (proposal **BREAKING**, tooling): `npm test` no longer
accepts Jest flags; the two consumers (`specs/config.json`, `build.yml`) are updated in this ticket.

## Data & Persistence

None — no table, entity or migration. Browser `localStorage` keys (`oms.blotter.state.*`) are
unchanged; the e2e test runs in a fresh browser context.

## Events & Messaging

None — no event, outbox message or topic changes. Each e2e run creates one order on the dev stack
through the normal command API, as a manual test does; its `clOrdId` is unique per run
(UI-generated), so reruns never collide with the `(sessionId, clOrdId)` duplicate check.

## Domain, State & Orchestration

None — no state machine, pipeline or validation change. The e2e test observes the existing
NEW → UNACK → LIVE → FILLED path driven by the simulator.

## Alternatives & Decisions

- **D1 (main) — Vite 6 + Vitest 3 + `@vitejs/plugin-react`, in place, versions aligned with
  mission-control.** Rejected: (a) *keep CRA and patch* — the vulnerabilities and the `CI=false`
  workaround stay, CRA is unmaintained; (b) *Rsbuild/rspack or webpack 5 hand-configured* — keeps
  Jest and a webpack config to own, and a second toolchain beside mission-control's Vite;
  (c) *latest Vite/Vitest majors* — two Vite lines in one repo for no gain the ACs need. New
  devDependencies: vite, @vitejs/plugin-react, vitest, jsdom (replacing react-scripts' bundled
  webpack/Jest/jsdom). Removed: react-scripts, react-app-rewired, ajv.
- **D2 — One `vite.config.mts` for build and tests, ESM by extension, `package.json` stays CommonJS.**
  Rejected: `"type": "module"` — `scripts/bundle-size.js` uses `require`, and AC-1 runs it as
  `node scripts/bundle-size.js`; renaming it to `.cjs` would change the command.
- **D3 — `buffer` alias + a 2-line `polyfills.ts`** instead of `vite-plugin-node-polyfills`. Rejected:
  the plugin polyfills every Node built-in and adds a dependency for one global.
- **D4 — Playwright (`@playwright/test`), Chromium only, against a running stack; reachability
  checked in `globalSetup`.** Rejected: Cypress (heavier, second runner, weaker multi-tab/trace
  story); starting compose from the test (proposal: the test does not manage containers).
  New devDependency: `@playwright/test`; the Chromium binary is downloaded by
  `npx playwright install chromium`, not committed.
- **D5 — Identify the order by the `clOrdId` read from the submit request and the `orderId` from the
  banner; read `cumQty` from the detail modal.** Rejected: adding a visible clOrdId field or a
  `data-testid` to the UI (proposal: no UI change); seeding `localStorage` with a column layout
  (couples the test to `BlotterStateService`'s storage format).
- **D6 — Type-check in `npm run build` (`tsc --noEmit && vite build`), lint on demand only.**
  Rejected: no type check (a regression from CRA, which type-checked on build); lint in build (CRA's
  behaviour that forced `CI=false`). New devDependencies: eslint, typescript-eslint,
  eslint-plugin-react-hooks — the minimum that replaces `eslintConfig: react-app`'s hook rules.
- **D7 — `StaticFrontendTest` with JDK `HttpClient`.** Rejected: `TestRestTemplate`, which in Boot 4
  needs the extra `spring-boot-resttestclient` module.

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| Mock semantics differ: CRA `resetMocks` resets `jest.fn(impl)` to no implementation; Vitest 3 `mockReset` restores `impl`. A test that relied on the reset could pass for the wrong reason or fail. | `mockReset: true` keeps a reset before each test; the port keeps per-test `mockImplementation`s; AC-2 counts every case and the "make one fail" check confirms failures surface. |
| jsdom 16 (Jest 27) → jsdom 26 behaviour changes (e.g. `structuredClone`, layout APIs). | Port file by file; fix the test setup, not production code, unless the production code relied on a jsdom-16 quirk. |
| rsocket breaks in the browser without the webpack `ProvidePlugin`. | Alias + `polyfills.ts` imported first; AC-5 exercises streaming end to end (the blotter rows come over RSocket); `npm start` smoke in the plan. |
| `tsc --noEmit` under TS 6 fails on newly strict settings (`bundler` resolution). | Fix type errors in the plan's build task; no production behaviour change allowed — if a fix would change behaviour, stop and record it. |
| AG Grid DOM (`row-id`, `col-id`, `.ag-center-cols-container`) changes in an AG Grid upgrade. | Selectors are centralised in the spec's helpers; AG Grid is not upgraded here. |
| The e2e order is refused once 0102/0103/0104 land (unknown account, limits, closed session). | `ACC-SMOKE`/`AAPL`/10 match the smoke scripts that those tickets must keep green; env overrides; the brief obliges those designs to keep this test green. |
| Flaky fill timing on a cold stack. | 30 s waits; one order; `workers: 1`; failures keep trace and screenshot. |
| CI changes: removing `CI=false` makes a lint warning fatal again. | Vite build does not lint; nothing reads `CI` in the new build. |

## Test Strategy

Baseline before the port (verification evidence): `npm test -- --watchAll=false` under CRA →
number of test files and test cases.

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit + build command | `oms-ui/frontend/scripts/bundle-size.test.js` › `finds the main entry from index.html`, `fails naming index.html when there is no build`; verification runs `npm ci && npm run build && npm ls react-scripts react-app-rewired && node scripts/bundle-size.js` | `mainEntry()` returns the module script of a fixture `index.html` and the CLI prints raw/gzipped and exits 0 (exit 1 without a build); the build writes `build/index.html` + hashed `assets/*.js`/`*.css`; `npm ls` lists neither package (exit 1, empty tree). |
| AC-2 | unit (whole suite) | all ported `src/**/*.test.*` files, run by `npm test` (`vitest run`) | Exit 0, test-case count ≥ CRA baseline, 0 skipped (Vitest summary), no file deleted (file list diff); then one assertion is flipped temporarily and `npm test` exits ≠ 0 (verification evidence, then reverted). |
| AC-3 | integration (Spring Boot, random port) | `oms-ui/src/test/java/org/example/omsui/StaticFrontendTest#indexAndEveryReferencedAssetAnswer200` | `GET /` → 200 HTML with `#root` and a module script; every referenced script and stylesheet → 200. Runs in `./gradlew -p oms-ui check`, after `bootJar`'s build in verify. |
| AC-4 | unit (config) + manual run | `oms-ui/frontend/scripts/vite-config.test.ts` › `dev server listens on 3000 and proxies /api to oms-core`; verification: `npm start`, `curl -i localhost:3000/` and `curl -i localhost:3000/api/query/orders` with oms-core up and down | Loaded config (`loadConfigFromFile`) has `server.port 3000`, `strictPort`, `proxy['/api'].target === 'http://localhost:8090'`; live: 200 app page; `/api` answer from oms-core, or the dev-server proxy error naming `localhost:8090` when it is down. |
| AC-5 | e2e (Playwright, compose stack) | `oms-ui/frontend/e2e/order-fill.spec.ts` › `MARKET BUY order fills and appears in both blotters` | Order entered via the Order Entry tab, created banner, row with that clOrdId in Orders blotter (streaming) with state FILLED and cumQty = qty, ≥1 execution row for the order, all ≤ 30 s after submit; `npm run e2e` exits 0. |
| AC-6 | e2e (negative run) + unit (config) | same spec run with `docker compose stop exchange-simulator`; `oms-ui/frontend/e2e/playwright-config.test.ts` › `keeps trace and screenshot on failure, 30 s waits, no retries` | Run fails < 60 s after submit with `order <clOrdId> not FILLED` in the output, `test-results/**/trace.zip` and a PNG exist, exit ≠ 0; config asserts `trace: 'retain-on-failure'`, `screenshot: 'only-on-failure'`, `expect.timeout ≤ 30000`, `retries 0`. |
| AC-7 | unit + e2e (negative run) | `oms-ui/frontend/e2e/reachability.test.ts` › `throws naming the URL when nothing answers`, `resolves when the URL answers` (`// @vitest-environment node`, local `http.createServer` / a closed port); verification: `E2E_BASE_URL=http://localhost:59999 npm run e2e` | Error message contains the URL and the call returns within the timeout; the real run exits ≠ 0 in < 60 s with the URL in its output and no browser test executed. |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract file touched. |
| P-02 | Specification before code, generated models only | n/a | No API or message change; no models. |
| P-03 | Never edit generated code | comply | Nothing under `build/generated*` is touched; `frontend/build` is output only. |
| P-04 | Contracts evolve compatibly | n/a | No contract change; the tooling-only BREAKING change (`npm test` flags) is declared in the proposal and both consumers are updated here. |
| P-05 | Every state change is recorded in the event log | n/a | No oms-core change; the e2e order goes through the normal command path. |
| P-06 | Kafka only through the transactional outbox | n/a | No messaging code. |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change. |
| P-08 | Concurrency and idempotency are explicit | n/a | No order-update code; e2e uses a unique UI-generated clOrdId per run. |
| P-09 | Commands and queries stay separate | n/a | UI calls unchanged; no API change. |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No state logic. |
| P-11 | Layering and conventions | comply | Follows mission-control's Vite/Vitest layout; the one Java test sits beside `OmsUiApplicationTests`; no production Java change. |
| P-12 | Jackson 3 only | n/a | No Java data binding. |
| P-13 | Errors and validation follow the framework specs | n/a | No API or validation change. |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC has a named test (table above); tooling tests (`bundle-size`, `vite-config`, `reachability`, `playwright-config`, `StaticFrontendTest`) are written before the code they check; AC-5..7 runs are recorded as evidence. |
| P-15 | Observability | n/a | No backend flow added; the e2e failure output (step names, trace, screenshot) is the diagnostic. |
| P-16 | Security | comply | Removes ~28 vulnerable CRA build dependencies; no secrets; e2e base URL, symbol and account come from env vars with non-secret defaults. |
| P-17 | Simplicity and dependencies | comply | Every added/removed dependency is recorded in D1, D3, D4, D6, D7; no Gradle task added; no UI behaviour change. |
| P-18 | Modules build standalone | comply | `./gradlew -p oms-ui check` still builds the frontend via `buildReact`; Dockerfile unchanged; oms-ui `verify` runs `npm test` then the Gradle check. |
| P-19 | Documentation follows behaviour | comply | KB pages and `oms-ui` README/ARCHITECTURE updated (below); openwiki left to its generator. |

## Knowledge Base Updates

- `oms-knowledge-base/architecture/context/oms-ui.md` — build toolchain is Vite/Vitest (dev server
  3000 proxying `/api` to 8090, output `build/`), Buffer polyfill note.
- `oms-knowledge-base/ui/admin-ui.md` — "built with react-scripts" → Vite.
- `oms-knowledge-base/delivery/testing.md` — the browser e2e tier: Playwright, `npm run e2e`
  against the compose stack, `E2E_BASE_URL` / `E2E_SYMBOL` / `E2E_ACCOUNT` / `E2E_QTY`, artefacts in
  `test-results/`, not in CI yet; oms-ui unit tests run with Vitest.
- `oms-knowledge-base/delivery/ci-cd.md` — oms-ui npm row stays `npm test` (now Vitest); note the
  removed `CI=false` workaround if it is mentioned.
- `oms-knowledge-base/architecture/technical-debt/technical-debt-register.md` — close the CRA /
  missing-browser-test items if registered; otherwise no change.
- Module docs (not KB): `oms-ui/README.md` (stack, structure, frontend test and e2e commands) and
  `oms-ui/docs/ARCHITECTURE.md` (`buildReact` label, `config-overrides.js` line, CRA debt line).
- `openwiki/` pages that mention CRA are generated; they are refreshed by the OpenWiki run, not hand-edited.
