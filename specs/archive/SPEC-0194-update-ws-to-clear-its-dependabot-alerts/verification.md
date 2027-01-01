# Verification — SPEC-0194: Update ws to clear its Dependabot alerts

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Commands without a log were run by hand on 2026-12-30 on the final lock files.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | mission-control installs a fixed version | `npm ci` exits 0; `npm ls ws --all` lists only 8.23.4 (8.22.2 before). The acceptance reviewer repeated it in a clean copy | PASS |
| AC-2 | oms-ui/frontend installs a fixed version | As AC-1: only 8.23.4 (8.23.1 before) | PASS |
| AC-3 | No other package changes | Names and versions of all packages compared with `HEAD`: the only difference in both lock files is `ws` | PASS |
| AC-4 | All checks pass | `spec verify` passed, see Automated Evidence | PASS |
| AC-5 | Both builds work | `npm run build` exits 0 in both modules (task T-4). `spec verify` does not run it; the acceptance reviewer repeated it in a clean copy | PASS |

## Goal Assessment

The goal is met as far as it can be before the push: both modules install a version outside the affected range,
and all tests, checks and builds pass.

- **Open until the push:** that GitHub shows no open alert for `ws` (alerts 24 and 25). It is checked and reported then.
- **Left out on purpose:** `parse5` and `semver`, which Dependabot dismissed by its own rule.

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract change |
| P-02 | Specification before code, generated models only | N/A | No API or message change |
| P-03 | Never edit generated code | PASS | npm wrote the lock files |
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
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | The existing suites run on jsdom, which uses `ws`; the other ACs are commands with a pass or fail result, as the approved design states |
| P-15 | Observability | N/A | No service code |
| P-16 | Security | PASS | A known vulnerability removed; the package matches the hash that npm publishes and has no install script |
| P-17 | Simplicity and dependencies | PASS | No new dependency and no override; decisions are in design.md |
| P-18 | Modules build standalone | PASS | `spec verify` ran both modules |
| P-19 | Documentation follows behaviour | PASS | No page names a `ws` version |

## Reviews

<!-- They run on the finished diff, before the full `spec verify` run. Findings = the number of rows
     with that source in the second table; 0 states that the review found nothing. -->

| Review | Ran | Findings |
|---|---|---|
| code-review | yes | 0 |
| security-review | yes | 0 |
| acceptance-review | yes | 0 |

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|

The reviews found nothing. The security review was demanded because of `SecurityConfig.java`, which another
session is changing; it ran on the two lock files of this ticket.

## Automated Evidence

`evidence/last-run.json`, result **pass**, 2026-12-30 22:51 UTC. Policy check: pass, no warnings.

| Module | Command | Exit | Result |
|---|---|---|---|
| mission-control | `npm run typecheck` | 0 | |
| mission-control | `npm test` | 0 | 75 + 5 passed |
| oms-ui | `npm --prefix frontend test` | 0 | 621 passed |
| oms-ui | `npm --prefix frontend run lint` | 0 | 0 errors, 8 warnings |
| oms-ui | `./gradlew check` | 0 | build successful |

## Follow-ups

None.

## Verdict

Verdict: GOAL MET
