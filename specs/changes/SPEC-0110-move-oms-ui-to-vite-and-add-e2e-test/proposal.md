# Proposal — SPEC-0110: Move oms-ui to Vite and add e2e test

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

Ticket goal: move oms-ui from Create React App to Vite, and add one browser end-to-end test from
order entry through fill to the blotter (review 2026-12-04, findings M-4 and M-7).

**M-4, the build tool.** `oms-ui/frontend` builds with `react-scripts@5.0.1`, the last Create React
App release, through `react-app-rewired` (`config-overrides.js` adds webpack fallbacks and a
`Buffer` `ProvidePlugin` for the rsocket libraries). CRA is unmaintained:
- `npm install` reports about 28 vulnerabilities, all in react-scripts' pinned build tools (Jest 27,
  webpack-dev-server, svgo, workbox). They have been accepted as risk because the only fix is to
  leave CRA.
- The CI workflow has to set `CI=false` for oms-ui because react-scripts turns lint warnings into
  errors (`.github/workflows/build.yml`).
- Its Jest 27 and webpack 5 lag React 19 and TypeScript 6, which the module already uses.
The repository already has a Vite + Vitest frontend (`mission-control`), so the target is known.

**M-7, no browser test.** The UI is tested only by unit tests in jsdom (46 test files) with mocked
services. Nothing proves that a trader can enter an order in the real UI and see it fill in the
blotter: the path from the order ticket through oms-core, Kafka, the exchange simulator and the
streaming service back to the RSocket blotter is checked by hand. The coming tickets that change
this path (SPEC-0097 authentication, SPEC-0099 redrive UI, SPEC-0098 role split) would then land
with no regression check on the trader's main journey.

Doing nothing keeps the unmaintained toolchain and its vulnerabilities, and leaves the primary user
journey untested before the authentication work changes how the UI calls the APIs.

Related pages: `oms-knowledge-base/architecture/context/oms-ui.md`,
`oms-knowledge-base/delivery/testing.md`, `oms-knowledge-base/delivery/ci-cd.md`.

## What Changes

- The frontend builds, serves in development and runs its unit tests with Vite and Vitest instead of
  react-scripts / react-app-rewired / Jest. `react-scripts`, `react-app-rewired` and
  `config-overrides.js` are removed.
- The npm scripts keep their names: `npm start` (dev server), `npm run build` (production build),
  `npm test` (unit tests, single run). The dev server keeps port 3000 and proxies the API to
  `http://localhost:8090`, as the CRA `proxy` setting does today.
- The production build still lands in `oms-ui/frontend/build/`, so the Gradle `copyReactBuild` task,
  the Dockerfile and the Spring Boot jar serve it unchanged in behaviour.
- `scripts/bundle-size.js` (SPEC-0060) reports the main entry bundle of the Vite build.
- **BREAKING (developer tooling only):** `npm test -- --watchAll=false` is a Jest flag and no
  longer applies. Consumers: the oms-ui `verify` command in `specs/config.json` and the oms-ui row
  of the `npm` job in `.github/workflows/build.yml`. `npm test` alone becomes the non-watch run.
- New: one Playwright browser test, run with `npm run e2e` against a running compose stack, that
  enters a market order in the Order Entry tab and waits for it to show FILLED in the Orders blotter
  and its execution in the Executions blotter.
- No change to what a user sees or does in the UI, to any API, contract, message or table.

## Scope

### In scope

- Vite build, dev server and Vitest unit tests for `oms-ui/frontend`, with the existing unit tests
  ported (Jest APIs to their Vitest equivalents) and all passing.
- The rsocket `Buffer` polyfill and the other CRA-specific pieces (`%PUBLIC_URL%`, `react-app-env.d.ts`,
  `process.env.NODE_ENV`, ESLint `react-app` config) replaced by their Vite equivalents.
- Playwright as a dev dependency, its config, the one e2e test and an `npm run e2e` script; base URL
  from `E2E_BASE_URL`, default `http://localhost:8080` (the compose `oms-ui` container).
- The documentation of how to build, run and test the UI: `oms-ui/README.md` and the knowledge-base
  pages listed under Impact.

### Out of scope

- Running the e2e test in CI. CI has no compose stack today; adding one is its own ticket (see Open
  Questions).
- More e2e tests than the one journey (cancel, replace, reject, client order placement, operator
  views): later tickets add them on this harness.
- Any UI behaviour or styling change, and any upgrade of React, AG Grid or rsocket beyond what Vite
  needs.
- Authentication in the UI and in the e2e test: SPEC-0097 (its proposal must extend this e2e test to
  log in). Redrive views: SPEC-0099. Role-based restrictions: SPEC-0098.
- Pre-trade limits (SPEC-0103) and trading sessions (SPEC-0104), which may change whether the e2e
  order is accepted: those tickets keep this test green (see Open Questions).
- The oms-ui Spring Boot backend (config, market data proxy), except what serving the new build needs.
- mission-control and the other modules.

## Acceptance Criteria

- **AC-1** — Given the migrated frontend, when `npm ci` and `npm run build` run in `oms-ui/frontend`,
  then both exit 0, `build/index.html` and its hashed JavaScript and CSS assets are written,
  `npm ls react-scripts react-app-rewired` lists neither package, and `node scripts/bundle-size.js`
  prints the raw and gzipped size of the main entry bundle and exits 0.
- **AC-2** — Given the unit tests that pass under CRA before the migration (count of test files and
  test cases recorded in the verification), when `npm test` runs once without watch, then it exits 0
  with at least the same number of test cases passing and none skipped or deleted; and given one
  test is made to fail, `npm test` exits non-zero.
- **AC-3** — Given `./gradlew -p oms-ui check bootJar` has built the jar, when the jar runs and `GET /`
  is requested, then it answers 200 with the Vite-built `index.html`, and every script and
  stylesheet that page references answers 200 (checked by an oms-ui test or the e2e smoke step).
- **AC-4** — Given `npm start` is running, when `GET http://localhost:3000/` is requested, then it
  answers 200 with the app page; and when a request under `/api/` is sent to port 3000, it is
  forwarded to `http://localhost:8090` (the response comes from oms-core, or a proxy error naming
  that target when oms-core is down).
- **AC-5** — Given the compose stack is up (oms-core, Kafka, streaming service, exchange simulator,
  price service and oms-ui on `http://localhost:8080`), when `npm run e2e` runs, then a browser opens
  the UI, enters a MARKET BUY order with a unique `clOrdId` through the Order Entry tab, sees the
  created confirmation, finds that `clOrdId` in the Orders blotter (streaming mode, the default) with
  state FILLED and `cumQty` equal to the order quantity, finds at least one execution for the order
  in the Executions blotter, all within 30 s of submitting, and the run exits 0.
- **AC-6** — Given the stack is reachable but the fill never arrives (e.g. the exchange simulator is
  stopped), when `npm run e2e` runs, then the test fails within 60 s of submitting with a message
  naming the step that did not complete (e.g. "order … not FILLED"), keeps a screenshot and
  Playwright trace of the failure, and the run exits non-zero.
- **AC-7** — Given nothing answers at `E2E_BASE_URL`, when `npm run e2e` runs, then it exits non-zero
  within 60 s with a message naming that URL, instead of hanging.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-ui only (`frontend/` toolchain and tests; `build.gradle` only if the build task needs an adjustment). |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none. The e2e test creates one order per run on the dev stack, as a manual test would. |
| Consumers (oms-ui, downstream) | No user-visible change. Developer tooling: `specs/config.json` → `modules.oms-ui.verify` runs `npm test -- --watchAll=false --passWithNoTests`, a Jest-only form; it must become `npm test` (or the Vitest equivalent with `--passWithNoTests`). The same change applies to `.github/workflows/build.yml` (oms-ui `npm` row) and the `CI=false` workaround there can go. Neither file is edited by this proposal; the design names the change and the maintainer applies the `specs/config.json` part. The compose `CORS_ALLOWED_ORIGINS` already includes `http://localhost:3000`, so the dev server port stays. |
| Knowledge base | `architecture/context/oms-ui.md` (build toolchain), `delivery/testing.md` (the browser e2e tier and how to run it), `delivery/ci-cd.md` (oms-ui npm command), `architecture/technical-debt/technical-debt-register.md` (close the CRA / missing-e2e items if registered); `oms-ui/README.md`. |

## Open Questions

- [resolved] Which unit-test runner replaces Jest? → assumption: Vitest with jsdom and
  `@testing-library/jest-dom`, as in `mission-control`; reversible, test code only.
- [resolved] Which browser test tool? → assumption: Playwright (`@playwright/test`), Chromium only.
- [resolved] Where does the e2e test run against? → assumption: an already running compose stack
  (`docker compose up -d`), base URL `E2E_BASE_URL` defaulting to `http://localhost:8080`; the test
  does not start or stop containers itself.
- [resolved] Is the e2e test part of `npm test`, the module `verify` or CI? → assumption: no; it is
  run on demand with `npm run e2e` and its result is recorded in the verification. Adding a
  compose stack to CI is a separate ticket.
- [resolved] Which order does the test send? → assumption: a MARKET BUY DAY order for a small
  quantity on an instrument the price service knows, because the simulator fills only market-leg
  orders and needs a reference price; no `leg`, so it is a market order sent to the venue.
- [resolved] Where does the Vite build go? → assumption: `outDir: build`, so Gradle, the Dockerfile
  and `bundle-size.js`'s directory stay; only the file-name pattern in `bundle-size.js` changes.
- [resolved] Dev server port → assumption: keep 3000 (`server.port`), matching the CORS allowlist and
  existing habits.
- [deferred] Keeping the e2e test green once SPEC-0097 (authentication), SPEC-0103 (pre-trade
  limits) and SPEC-0104 (trading sessions) land → safe to defer: this ticket runs before them; each
  of those proposals must state how the e2e journey still passes (log in; an account with limits;
  a venue session open whenever the compose stack runs).
