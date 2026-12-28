# Verification — SPEC-0181: Use the outlined OMSLab logo everywhere

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | The name is the same outlines in five files, never text | `repo.test.mjs` "the name is the same lettering everywhere" (evidence/oms-knowledge-base-5.log, as for the other checks of this file) | PASS |
| AC-2 | One image "OMSLab logo"; colours from the text and the accent token | `OmsLabLogo.test.tsx`; `App.test.jsx` "the header shows the OMSLab logo and no other brand"; `styleRules.test.ts` (evidence/oms-ui-1.log) | PASS |
| AC-3 | Header height unchanged; logo whole and undistorted | `App.test.jsx` "the logo fits the header" (evidence/oms-ui-1.log); measured in Chromium, see below | PASS |
| AC-4 | Simplified flask in the served favicon, three steps elsewhere | `StaticFrontendTest#theTabIsOmsLab`, which reads the icon that the jar serves; `repo.test.mjs` "the flask is the same drawing everywhere, and simplified in the favicon" | PASS |
| AC-5 | Backgrounds are `#0e1318` | `repo.test.mjs` "the logo files are complete and load nothing" | PASS |
| AC-6 | Title with OMSLab; nothing loaded from outside | the same test; the component's name in `OmsLabLogo.test.tsx` | PASS |
| AC-7 | Avatar square, link preview 1280 × 640 | `repo.test.mjs` "the avatar is square and the link preview is 1280 x 640" | PASS |

## Goal Assessment

Every place that shows the logo has the same outlined name, and the GitHub images have their sources in the repository. The built front end was looked
at in Chromium with a stubbed sign-in: the header is 56 px high, the logo 156 × 42 px, and the drawing ends at 233 of 237 units.

The avatar and the link preview were exported as PNG, 1024 × 1024 and 1280 × 640, with `#0e1318` on all four edges. They appear on GitHub once the
maintainer uploads them, which the proposal leaves to the maintainer.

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
| P-11 | Layering and conventions | PASS | The existing component is changed in place, colours from the tokens |
| P-12 | Jackson 3 only | N/A | No JSON code |
| P-13 | Errors and validation follow the framework specs | N/A | No error answer |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Each AC has a passing test; each failed before the change |
| P-15 | Observability | N/A | Static text and images only |
| P-16 | Security | PASS | No input or endpoint; the SVG files hold no script and no external reference, which a test checks |
| P-17 | Simplicity and dependencies | PASS | No dependency, build change or font file |
| P-18 | Modules build standalone | PASS | oms-ui passed its own check |
| P-19 | Documentation follows behaviour | PASS | `ui/design-system.md`, `ui/admin-ui.md` and `log.md` updated |

## Reviews

| Review | Ran | Findings |
|---|---|---|
| code-review | yes | 0 |
| security-review | n/a: no security-relevant path is changed | 0 |
| acceptance-review | yes | 2 |

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | acceptance-review | The AC-2 test would accept a second image with another name in the header | fixed | `App.test.jsx` now asserts that the header holds exactly one image, named "OMSLab logo" |
| F-2 | acceptance-review | An edit of a file in `.github/readme` after a passing run does not make the evidence stale | rejected | A documented limit for documents (`specs/README.md`, "Re-running a verification"). No logo file changed after the run, and CI runs the same tests on every push |

## Automated Evidence

`evidence/last-run.json`: 2026-12-28 17:28 UTC, result **pass**, policy check 0 errors.

| Module | Command | Exit | Time |
|---|---|---|---|
| oms-ui | `npm --prefix frontend test` | 0 | 115 s |
| oms-ui | `npm --prefix frontend run lint` | 0 | 11 s |
| oms-ui | `./gradlew check` | 0 | 59 s |
| oms-knowledge-base | `node ../tools/okf-check/okf-check.mjs .` | 0 | 2 s |
| oms-knowledge-base | `npm --prefix ../tools/okf-check test` | 0 | 13 s |
| oms-knowledge-base | `node ../tools/okf-check/check-kb-refs.mjs ..` | 0 | 3 s |
| oms-knowledge-base | `node ../tools/docs-check/docs-check.mjs --root ..` | 0 | 3 s |
| oms-knowledge-base | `npm --prefix ../tools/docs-check test` | 0 | 13 s |

621 front-end tests, 17 Gradle tests of oms-ui and 107 checks of the documentation tools: 0 failed, 0 skipped.

The working tree also held changes that do not belong to this ticket: archive moves and other tickets under `specs/`.

## Follow-ups

- For the maintainer: upload the two PNGs in GitHub's web settings.

## Verdict

Verdict: GOAL MET
