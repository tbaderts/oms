# Proposal — SPEC-0192: Fix the Dependabot alerts in the npm packages

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

Dependabot alerts were turned on for the public `oms` repository on 2026-12-30 and reported 14 open
alerts at once, 6 of them critical. They cover six npm packages in `mission-control` and
`oms-ui/frontend`:

| Package | Installed | Fixed in | Module | Alerts |
|---|---|---|---|---|
| `vite` | 6.4.5 | 6.4.6 | both | 2 critical: remote code execution through a development server that the network can reach |
| `tinypool` | 1.1.1 | 2.1.2 | both | 4 critical: prototype pollution that can lead to code execution; comes with Vitest 3 |
| `vitest` | 3.2.7 | 4.1.11 | both | 2 medium: file read through a mock |
| `@vitest/mocker` | 3.2.7 | 4.1.12 | both | 4 medium: the same file read, and code injection through a mock |
| `minimatch` | 11.0.10 | 11.0.25 | oms-ui | 1 medium: slow pattern compilation; comes with typescript-eslint |
| `hono` | 4.13.17 | 4.13.26 | mission-control | 1 low: AWS Lambda adapters, which Mission Control does not use |

Only `hono` is a runtime dependency. The others run on the maintainer's machine and in CI. Until they
are fixed, a real new alert is hard to see among the old ones.

## What Changes

- Both modules use versions of the six packages that have none of the 14 reported vulnerabilities.
- Vitest moves to a new major version, because no 3.x release has the fixes. Test code and test
  configuration change where the new version needs it.
- Nothing changes for users of the OMS UI or Mission Control.

## Scope

### In scope

- `package.json`, `package-lock.json`, and the Vite and Vitest configuration of `mission-control` and
  `oms-ui/frontend`.
- Existing tests that the new Vitest version breaks.

### Out of scope

- **The 5 alerts that Dependabot dismissed by its own rule** for low-risk development packages:
  `parse5` (both modules), `ws` (mission-control) and `semver` (oms-ui, twice). `parse5` needs a new
  major version of jsdom.
- **Other updates:** Vite 7 or 8, React, TypeScript, ESLint, and packages without one of the 14 alerts.
- **CodeQL findings**, and Dependabot's automatic pull requests.
- **developer-cockpit and knowledge-server**, where Dependabot alerts are still off.

## Acceptance Criteria

- **AC-1** — Given a clean install from the lock file of `mission-control`, when `npm audit` runs, then it
  reports none of the advisories GHSA-p4f5-76q4-ffq7, GHSA-5gmw-xhrv-c9v3, GHSA-85c8-ppgw-ccpr,
  GHSA-82fw-gwwq-j7x9, GHSA-qxg6-89mg-rqv8 and GHSA-fchq-xxfc-3c5m.
- **AC-2** — Given a clean install from the lock file of `oms-ui/frontend`, when `npm audit` runs, then it
  reports none of the advisories GHSA-p4f5-76q4-ffq7, GHSA-5gmw-xhrv-c9v3, GHSA-85c8-ppgw-ccpr,
  GHSA-82fw-gwwq-j7x9, GHSA-qxg6-89mg-rqv8 and GHSA-p9q2-3w37-w9wr.
- **AC-3** — Given the updated packages, when the tests of both modules run, then they pass, and every
  test that ran before the update still runs: no test file or test is removed, skipped or excluded.
- **AC-4** — Given the updated packages, when mission-control's type check and build and oms-ui's type
  check, lint and build run, then each exits 0.
- **AC-5** — Given the updated packages, when `npm ci` runs in each module, then it exits 0 and reports no
  conflicting peer dependency.
- **AC-6** — Given the two built user interfaces, when each is opened in a browser from its production
  build, then the first page renders without a script error.

After the push, GitHub closes the alerts by itself when it reads the new lock files. That is checked then
and reported; it cannot be evidence for the gate, which comes before the push.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-ui, mission-control |
| Contracts (OpenAPI / Avro) | None |
| Data (tables, migrations) | None |
| Events / Kafka topics | None |
| Consumers (oms-ui, downstream) | None at runtime. Every checkout needs `npm ci` in both modules after the change |
| Knowledge base | None expected: no page names a Vite or Vitest version |

## Open Questions

- [resolved] Which Vitest version? → assumption: the newest 4.1.x, the smallest step that has the fixes.
  Vitest 5 is a second major version without a benefit for this goal.
- [resolved] Are the 5 dismissed alerts part of this ticket? → assumption: no. The goal names the 14 open
  ones. A lock file refresh may fix `ws` and `semver` on the way, which is welcome but not required.
- [resolved] What if a package has no compatible fixed version? → assumption: the ticket is blocked with the
  reason. No alert is dismissed and no version is forced against a package's stated range without asking.
