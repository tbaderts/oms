# Design — SPEC-0192: Fix the Dependabot alerts in the npm packages

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- Both modules pin `vite` 6.4.5 and `vitest` 3.2.7 in `package.json`. `hono` is `^4.7.0` there and locked at
  4.13.17. `tinypool`, `@vitest/mocker` and `minimatch` 11 come in through other packages.
- mission-control has two Vitest projects in `vitest.config.ts` and runs `LoadGenerator.test.ts` separately
  (SPEC-0115). oms-ui configures Vitest in `vite.config.mts`.
- `oms-ui/frontend/.npmrc` sets `legacy-peer-deps=true`, so npm does not check peer dependencies there.
- CI and the Gradle build of oms-ui use Node 22 and npm 10.

**I tried the whole update in a scratch copy on 2026-12-30.** What it showed:

| Point | Result |
|---|---|
| The reported vulnerabilities | All gone in both modules. Vitest 4 no longer uses `tinypool` |
| mission-control | Needs no change to code, tests or configuration. All tests, type check and build pass |
| oms-ui | 588 of 621 tests pass unchanged. The other 33 are one file, `OMSApiService.test.ts`, with one cause; with the fix below they pass |
| Lint, type check, build | Pass |
| Both builds in headless Chrome | Render without a script error |
| npm 10 in mission-control | Crashes while resolving (`Cannot read properties of null (reading 'edgesOut')`). npm 11 resolves it, and npm 10's `npm ci` installs the resulting lock file |

## Approach

### 1. mission-control

- `package.json`: `vite` 6.4.6, `vitest` 4.1.12. `hono` keeps its range `^4.7.0`.
- Lock file: `npx npm@11 install --package-lock-only`, then `npx npm@11 update hono --package-lock-only`
  (4.13.28 in the trial), then `npm ci` with npm 10.

### 2. oms-ui/frontend

- `package.json`: `vite` 6.4.6, `vitest` 4.1.12.
- Lock file: `npm install --package-lock-only`, then `npm update minimatch --package-lock-only` (11.0.31 in the
  trial), then `npm ci`.
- `src/services/OMSApiService.test.ts`: Vitest 4 calls a mock that is used with `new` as a constructor, and an
  arrow function cannot be one. The mock's implementation becomes a `function`:

  ```ts
  MockedApiClient.mockImplementation(function () {
    return { get: mockGet, post: mockPost } as unknown as ApiClient;
  });
  ```

- `src/services/orderTicket.test.ts`: the title `rejects quantity %p` becomes `%s`. Vitest 4 does not fill in `%p`, so
  seven tests would have the same name. No assertion changes.

## Contract Changes

None — no OpenAPI or Avro contract is involved.

## Data & Persistence

None — nothing is stored.

## Events & Messaging

None — no events, messages or topics.

## Domain, State & Orchestration

None — no order state or validation.

## Alternatives & Decisions

- **Decision — Vitest 4.1.12.** Vitest 5 also has the fixes but is a second major version. Overriding `tinypool` to 2.x
  under Vitest 3 was rejected: it is outside Vitest 3's stated range and leaves the `@vitest/mocker` alerts.
- **Decision — npm 11 for one lock file, only to write it.** Deleting the lock file and resolving from nothing with npm
  10 was rejected: it would update every package at once. The npm version of CI and Gradle does not change.
- **Decision — transitive packages are updated in the lock file, without `overrides`.** The parents' ranges already allow
  the fixed versions.
- **Decision — how AC-5 is judged for oms-ui.** `npm ci` cannot report peer conflicts there because of `.npmrc`. So
  `npm ls` is compared too: today it names one conflict (`picomatch` 2.3.2 for `fdir`), and the update must not add
  another. Fixing that old one is not part of this ticket.
- **Decision — no permanent test for the advisories.** Dependabot now watches the lock files. A test that calls
  `npm audit` would fail on the day a new advisory appears, without a change in the code.

## Risks & Mitigations

- **A test passes for a wrong reason under the new major version.** The names of all tests are compared before and after,
  and the one changed mock still has to deliver the calls that 33 tests assert.
- **Other packages move in the lock files.** The version changes of runtime packages are listed from the lock file
  diff and reviewed; only `hono` may change among them.
- **Another session uses the same checkout.** `npm ci` replaces `node_modules` in both modules, so a test run of these
  modules in another session would fail for a few seconds.

## Test Strategy

The commands run in the verify stage or in the task named in tasks.md; their output is recorded in verification.md.

| AC | Level | Test | What it asserts |
|---|---|---|---|
| AC-1 | command | `npm audit --json` in mission-control after `npm ci` | None of the six advisory ids is in the output; the same command finds all six before the change |
| AC-2 | command | `npm audit --json` in oms-ui/frontend after `npm ci` | As AC-1, with its six ids |
| AC-3 | unit | Both suites (`npm test`), with `OMSApiService.test.ts` and `orderTicket.test.ts`; `npx vitest list --json` before and after | All pass; the sets of tests are equal (80 and 621), apart from the seven `%p` titles; the skipped tests are the same |
| AC-4 | command | `npm run typecheck`, `npm run build`; oms-ui `npm run lint`, `npm run build` | Exit 0 |
| AC-5 | command | `npm ci` in both modules, with npm 10; `npm ls` before and after | Exit 0; no conflict that was not there before |
| AC-6 | browser | A one-off script with oms-ui's Playwright and headless Chrome opens both production builds | The page has text and no script error is raised |

In AC-6 no backend runs, so oms-ui shows its sign-in error page. That proves that the bundle loads and React renders,
not the pages behind the sign-in; those are covered by the component tests.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract changes |
| P-02 | Specification before code, generated models only | n/a | No API or message changes |
| P-03 | Never edit generated code | comply | No generated source is touched; the lock files are written by npm, not by hand |
| P-04 | Contracts evolve compatibly | n/a | No contract changes |
| P-05 | Every state change is recorded in the event log | n/a | No order state |
| P-06 | Kafka only through the transactional outbox | n/a | No Kafka |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema |
| P-08 | Concurrency and idempotency are explicit | n/a | No commands or persistence |
| P-09 | Commands and queries stay separate | n/a | No oms-core code |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No order state |
| P-11 | Layering and conventions | n/a | No Java code, no new files in the modules |
| P-12 | Jackson 3 only | n/a | No Java code |
| P-13 | Errors and validation follow the framework specs | n/a | No API |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | AC-3 is the existing test suites; the other ACs are commands with a pass or fail result, recorded in the evidence. No new behaviour needs a new test |
| P-15 | Observability | n/a | No service code |
| P-16 | Security | comply | Removes known vulnerabilities; no secrets, no lifecycle script is newly allowed |
| P-17 | Simplicity and dependencies | comply | No new direct dependency; three version changes, decisions above |
| P-18 | Modules build standalone | comply | `spec verify` runs both modules, oms-ui's `./gradlew check` included |
| P-19 | Documentation follows behaviour | comply | See Knowledge Base Updates |

## Knowledge Base Updates

None — no page names a version of these packages, and `oms-ui/README.md` says "Vite 6", which stays true.
