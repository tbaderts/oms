# Verification — SPEC-0179: Brand the project as OMSLab

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | The header shows the OMSLab logo; no other brand | `App.test.jsx` "the header shows the OMSLab logo and no other brand" (evidence/oms-ui-1.log) | PASS |
| AC-2 | Footer "© 2031 OMSLab · OMS Admin Tool" | `App.footer.test.tsx` "shows the current year" (evidence/oms-ui-1.log) | PASS |
| AC-3 | Title, description and flask favicon in the build | `StaticFrontendTest#theTabIsOmsLab`, which reads the page and icon that the jar serves | PASS |
| AC-4 | The logo takes its colours from the tokens | `OmsLabLogo.test.tsx`; `styleRules.test.ts` (evidence/oms-ui-1.log). The admin tool has one theme (D4) | PASS |
| AC-5 | The README presents OMSLab; its images exist | `repo.test.mjs` "the README presents OMSLab", "the repository passes docs-check" | PASS |
| AC-6 | Nothing of the old brand is left | `repo.test.mjs` "nothing of the old brand is left" | PASS |

## Goal Assessment

The admin tool, its browser tab, the README and the knowledge base present the project as OMSLab, with the chosen flask. The built front end was also
looked at in Chromium with a stubbed sign-in: header, footer and title are right, and the logo is not cut off (its text ends at 220 of 232 units).

The goal also names the packages. The approved proposal gives them to SPEC-0180, so the shared goal is complete when that ticket is done.

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract |
| P-02 | Specification before code, generated models only | N/A | No contract or model |
| P-03 | Never edit generated code | N/A | No generated file in the diff; `openwiki/` untouched |
| P-04 | Contracts evolve compatibly | N/A | No contract |
| P-05 | Every state change is recorded in the event log | N/A | No order state |
| P-06 | Kafka only through the transactional outbox | N/A | Nothing is published |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change |
| P-08 | Concurrency and idempotency are explicit | N/A | No concurrent write |
| P-09 | Commands and queries stay separate | N/A | No command or query |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No transition |
| P-11 | Layering and conventions | PASS | One component replaces another in the same folder |
| P-12 | Jackson 3 only | N/A | No JSON code |
| P-13 | Errors and validation follow the framework specs | N/A | No error answer |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Each AC has a passing test; each failed before the change |
| P-15 | Observability | N/A | Static text and images only |
| P-16 | Security | PASS | No input or endpoint; the SVG files hold no script and no external link |
| P-17 | Simplicity and dependencies | PASS | No dependency, no build change |
| P-18 | Modules build standalone | PASS | oms-ui passed its own check |
| P-19 | Documentation follows behaviour | PASS | Three pages and `log.md` updated |

## Reviews

| Review | Ran | Findings |
|---|---|---|
| code-review | yes | 0 |
| security-review | n/a: no security-relevant path is changed | 0 |
| acceptance-review | yes | 3 |

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | acceptance-review | The AC-1 test did not see a brand name in an `alt` or `title` attribute | fixed | It checks `aria-label`, `alt` and `title` of every element |
| F-2 | acceptance-review | The renames are staged with their old content, and the two logo files are untracked | rejected | The state before the commit; the commit adds the ticket's paths explicitly |
| F-3 | acceptance-review | `evidence/` does not show the visual check of T-6 | fixed | Goal Assessment says what was looked at |

## Automated Evidence

`evidence/last-run.json`: 2026-12-28 11:42 UTC, result **pass**, policy check 0 errors.

| Module | Command | Exit | Time |
|---|---|---|---|
| oms-ui | `npm --prefix frontend test` | 0 | 72 s |
| oms-ui | `npm --prefix frontend run lint` | 0 | 4 s |
| oms-ui | `./gradlew check` | 0 | 29 s |
| oms-knowledge-base | `node ../tools/okf-check/okf-check.mjs .` | 0 | 2 s |
| oms-knowledge-base | `npm --prefix ../tools/okf-check test` | 0 | 6 s |
| oms-knowledge-base | `node ../tools/okf-check/check-kb-refs.mjs ..` | 0 | 2 s |
| oms-knowledge-base | `node ../tools/docs-check/docs-check.mjs --root ..` | 0 | 2 s |
| oms-knowledge-base | `npm --prefix ../tools/docs-check test` | 0 | 12 s |

620 front-end tests, 17 Gradle tests of oms-ui and 103 checks of the documentation tools: 0 failed, 0 skipped.

The working tree also held changes that do not belong to this ticket: archive moves and other tickets under `specs/`.

## Follow-ups

- SPEC-0180 renames the packages.
- For the maintainer: register omslab.org and a GitHub account or organisation, if wanted.

## Verdict

Verdict: GOAL MET
