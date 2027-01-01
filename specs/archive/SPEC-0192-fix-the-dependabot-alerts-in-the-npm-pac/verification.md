# Verification — SPEC-0192: Fix the Dependabot alerts in the npm packages

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Commands without a log were run by hand on 2026-12-30 on the final code, after `spec verify` passed.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | No reported advisory in mission-control | `npm audit --json`: all six ids present before the change, none after. Left are `jsdom`/`parse5` and `ws`, out of scope | PASS |
| AC-2 | No reported advisory in oms-ui/frontend | `npm audit --json`: all six ids present before the change, none after. Left are `jsdom`/`parse5` and `semver`, out of scope | PASS |
| AC-3 | All tests pass and none is lost | evidence/mission-control-2.log: 75 + 5 passed. evidence/oms-ui-1.log: 621 passed in 65 files. None skipped. `vitest list --json` before and after: 80 = 80 and 621 = 621, the same names apart from the seven `%p` titles. An earlier run failed on one timing test, see F-1 | PASS |
| AC-4 | Type checks, lint and builds | evidence/mission-control-1.log (type check), evidence/oms-ui-2.log (lint: 0 errors, 8 warnings), evidence/oms-ui-3.log (`./gradlew check`). `npm run build` exits 0 in both; in oms-ui it starts with `tsc --noEmit` | PASS |
| AC-5 | `npm ci` without a peer conflict | npm 10.9.9 exits 0 in both modules without a peer message; the acceptance reviewer repeated it in a clean copy. `npm ls --all`: no conflict in mission-control; in oms-ui only `picomatch` 2.3.2 for `fdir`, as before the change | PASS |
| AC-6 | Both builds render | Headless Chrome on both production builds: text on the first page, no script error. Without a backend oms-ui shows its sign-in error page | PASS |

## Goal Assessment

The goal is met as far as it can be before the push: none of the 14 reported vulnerabilities is left in
either module, and the tests, lint, type checks and builds pass.

- **Open until the push:** that GitHub shows no open alert for these packages. GitHub decides that when it
  reads the new lock files; it is checked and reported after the push.
- **Left out on purpose:** the five alerts that Dependabot dismissed by its own rule (`parse5`, `ws`, `semver`).
- **Not covered by AC-6:** the oms-ui pages behind the sign-in. The component tests cover them.

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract change |
| P-02 | Specification before code, generated models only | N/A | No API or message change |
| P-03 | Never edit generated code | PASS | The lock files were written by npm |
| P-04 | Contracts evolve compatibly | N/A | No contract change |
| P-05 | Every state change is recorded in the event log | N/A | No order state |
| P-06 | Kafka only through the transactional outbox | N/A | No Kafka |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema |
| P-08 | Concurrency and idempotency are explicit | N/A | No commands or persistence |
| P-09 | Commands and queries stay separate | N/A | No oms-core code |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No order state |
| P-11 | Layering and conventions | N/A | No Java code |
| P-12 | Jackson 3 only | N/A | No Java code |
| P-13 | Errors and validation follow the framework specs | N/A | No API |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | The existing suites prove AC-3; the other ACs are commands with a pass or fail result, as the approved design states. `OMSApiService.test.ts` failed 33 tests on Vitest 4 before its fix |
| P-15 | Observability | N/A | No service code |
| P-16 | Security | PASS | Known vulnerabilities removed, no secrets, no new install script |
| P-17 | Simplicity and dependencies | PASS | No new direct dependency. The R10 warning is answered in design.md → Alternatives & Decisions |
| P-18 | Modules build standalone | PASS | `spec verify` ran both modules |
| P-19 | Documentation follows behaviour | PASS | No page names a changed version; "Vite 6" in oms-ui/README.md stays true |

## Reviews

<!-- They run on the finished diff, before the full `spec verify` run. Findings = the number of rows
     with that source in the second table; 0 states that the review found nothing. -->

| Review | Ran | Findings |
|---|---|---|
| code-review | yes | 0 |
| security-review | yes | 0 |
| acceptance-review | yes | 2 |

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | acceptance-review | `mission-control/test/server/LoadGenerator.test.ts:56` (every send at most 50 ms late) can fail on a loaded machine, so `spec verify` or CI can fail on it | rejected | Real, but not caused by this ticket: run alternately at load 11 to 18, Vitest 3.2.7 and 4.1.12 each failed 3 of 10 runs. The test is unchanged; see Follow-ups |
| F-2 | acceptance-review | The security review was demanded because of `AccountEntitlementSpecifications.java`, which another session is changing in the same checkout | rejected | Not part of this ticket. The review ran on this ticket's six files anyway, and only this ticket's paths are committed |

## Automated Evidence

`evidence/last-run.json`, result **pass**, second run, 2026-12-30 21:22 UTC.

| Module | Command | Exit |
|---|---|---|
| mission-control | `npm run typecheck` | 0 |
| mission-control | `npm test` | 0 |
| oms-ui | `npm --prefix frontend test` | 0 |
| oms-ui | `npm --prefix frontend run lint` | 0 |
| oms-ui | `./gradlew check` | 0 |

Policy check: pass, with one warning (R10, see P-17).

The first run failed on the test of F-1 (71 ms late, 50 allowed) at a load of about 10. The second run passed
without a change to the code; it reused the oms-ui results of the first.

## Follow-ups

- **Make the timing test in `LoadGenerator.test.ts` independent of machine load.** It fails about 3 of 10 runs at a
  load of 11 to 18, with the old and the new Vitest. No ticket yet.
- **`parse5`** needs a new major version of jsdom in both modules. Dependabot dismissed the alerts as low risk.

## Verdict

Verdict: GOAL MET
