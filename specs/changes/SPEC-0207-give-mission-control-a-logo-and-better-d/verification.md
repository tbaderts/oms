# Verification — SPEC-0207: Give Mission Control a logo and better docs

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Tests of `mission-control/` ran in `evidence/mission-control-2.log`, those of `tools/docs-check/` in `evidence/oms-knowledge-base-5.log`.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | README opens with the banner, three or more illustrations | `tools/docs-check/test/repo.test.mjs` "the Mission Control README opens with its banner and has three illustrations" | PASS |
| AC-2 | Images are complete, load nothing, legible on light and dark | same file, "the Mission Control brand files are complete and load nothing", "the Mission Control images are complete and load nothing"; also rendered and looked at | PASS |
| AC-3 | README covers every feature, script, variable and fault | `mission-control/test/repo/docs.test.ts` "covers every feature", "names only scripts that exist, and all that a user runs", "lists every variable", "names every fault" | PASS |
| AC-4 | Knowledge base page covers the new features, checks pass | `mission-control/test/repo/docs.test.ts` "covers the suite, the faults and the stack verification"; okf-check, check-kb-refs and docs-check (evidence/oms-knowledge-base-1, -3, -4.log) | PASS |
| AC-5 | Logo on every view, favicon in the built UI | `mission-control/test/ui/App.test.tsx` "shows the logo on every view and marks the active tab"; `mission-control/test/repo/theme.test.ts` "the built page has its favicon" | PASS |
| AC-6 | Same drawing everywhere | `tools/docs-check/test/repo.test.mjs` "the Mission Control logo is the same drawing everywhere, and simplified in the favicon" | PASS |
| AC-7 | Values of oms-ui's tokens, no other colour, charts included | `mission-control/test/repo/theme.test.ts` "each token equals oms-ui's", "only tokens colour the UI", "every token that is used is defined", "every class has a rule"; `mission-control/test/ui/charts.test.tsx` renders the four charts | PASS |
| AC-8 | Contrast | `mission-control/test/repo/theme.test.ts` "the text and the chart lines are readable" | PASS |
| AC-9 | Behaviour as before | The component tests under `mission-control/test/ui/` pass; the diff of the existing files only adds to them | PASS |

## Goal Assessment

The goal has four parts, and each is there to be seen. The documentation is better: the README has a section for each feature, among them
the new ones (scenario suite, faults, stack verification), and the knowledge base page follows. It has vector illustrations: the
architecture, the course of a load run, the scenario suite. Docs and UI share a logo, and the README has a banner. The UI uses
the colours, type and corners of oms-ui, its charts included.

Left out on purpose: oms-ui's layout and component library (the proposal limits the alignment to the look), and any change to what the
UI does. The illustrations are drawn by hand, so a later change of the architecture has to change them too; no test can see that.

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | no contract is changed |
| P-02 | Specification before code, generated models only | N/A | no API or message |
| P-03 | Never edit generated code | PASS | no generated file is edited |
| P-04 | Contracts evolve compatibly | N/A | no contract change |
| P-05 | Every state change is recorded in the event log | N/A | no order state |
| P-06 | Kafka only through the transactional outbox | N/A | no message is sent |
| P-07 | Schema changes through new Liquibase changesets | N/A | no schema |
| P-08 | Concurrency and idempotency are explicit | N/A | no command or update |
| P-09 | Commands and queries stay separate | N/A | no command or query |
| P-10 | State transitions go through the state machine and task pipeline | N/A | no state transition |
| P-11 | Layering and conventions | PASS | `ui/` imports only from `ui/` and `shared/` |
| P-12 | Jackson 3 only | N/A | no Java |
| P-13 | Errors and validation follow the framework specs | N/A | errors are shown as before |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | every AC has an automated test; the findings were fixed test-first where a test can see them |
| P-15 | Observability | N/A | no server code |
| P-16 | Security | PASS | the images load nothing and hold no script; the security review found nothing |
| P-17 | Simplicity and dependencies | PASS | no new dependency; the tokens are repeated and compared by a test (design D1) |
| P-18 | Modules build standalone | PASS | the module builds without oms-ui; only a test reads its token file |
| P-19 | Documentation follows behaviour | PASS | `tools/mission-control.md`, `tools/index.md`, `ui/design-system.md`, `delivery/testing.md` and `log.md` are updated |

## Reviews

<!-- They run on the finished diff, before the full `spec verify` run. Findings = the number of rows
     with that source in the second table; 0 states that the review found nothing. -->

| Review | Ran | Findings |
|---|---|---|
| code-review | yes | 1 |
| security-review | yes | 0 |
| acceptance-review | yes (two rounds) | 7 |

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | code-review | The new tests read files of other modules that are not among the `inputs` in `specs/config.json`, so a repeated `spec verify` could reuse an old pass | fixed | The files are declared for mission-control and oms-knowledge-base; `docs.test.ts` "runs these tests again when a file changes that they read in another module" failed before and passes now |
| F-2 | acceptance-review | Recharts draws axes, the marker under the mouse and the highlighted point in greys and white of its own (`#666`, `#ccc`, `#fff`), which AC-7 excludes; the theme test could not see it | fixed | Each is set to a token in `charts.tsx`. New `test/ui/charts.test.tsx` renders all four charts, also under the mouse, and fails on any colour that is no token; it failed on the reviewed version |
| F-3 | acceptance-review | Two arrowheads of the architecture illustration were hidden behind the server box | fixed | The arrows end before the box; rendered and looked at |
| F-4 | acceptance-review | README and illustration present `LOSE_ACCEPT` as used by the suite; no scenario uses it | fixed | Both say so now |
| F-5 | acceptance-review | The README says that an investigation can go on after the step limit; each question starts from nothing | fixed | Sentence corrected. The UI's own note has the same flaw: see Follow-ups |
| F-6 | acceptance-review | The illustration says "one order each"; some scenarios create two or more | fixed | "one or a few orders each" |
| F-7 | acceptance-review | Price service and Keycloak were missing from the README's "Talks to", the price service from the illustration | fixed | Added |
| F-8 | acceptance-review | Second round (verdict MET): the tests accept a `var(--color-…)` name that the theme does not define, so a typo would draw a wrong colour unseen | fixed | `theme.test.ts` "every token that is used is defined"; it fails on a misspelt name |

## Automated Evidence

`spec verify` at 2027-01-02 12:12 UTC: **pass**. Policy check: 0 errors, 1 warning (R07, `oms-kafka-errors`: a change of SPEC-0203, not of this ticket).

| Module | Command | Exit | Time |
|---|---|---|---|
| mission-control | `npm run typecheck` | 0 | 20 s |
| mission-control | `npm test` | 0 | 69 s |
| stack | `npm run verify:stack` | 0 | 217 s |
| oms-knowledge-base | `node ../tools/okf-check/okf-check.mjs .` | 0 | 1 s |
| oms-knowledge-base | `npm --prefix ../tools/okf-check test` | 0 | 7 s |
| oms-knowledge-base | `node ../tools/okf-check/check-kb-refs.mjs ..` | 0 | 3 s |
| oms-knowledge-base | `node ../tools/docs-check/docs-check.mjs --root ..` | 0 | 2 s |
| oms-knowledge-base | `npm --prefix ../tools/docs-check test` | 0 | 8 s |
| spec-tooling | `node --test` | 0 | 304 s |
| spec-tooling | `node --test ../../tools/spec-hooks/check-hooks.test.mjs` | 0 | 3 s |
| spec-tooling | `node --test ../../tools/ci-status/ci-status.test.mjs` | 0 | 10 s |
| spec-tooling | `node --test ../../tools/release-check/release-check.test.mjs` | 0 | 1 s |

Mission Control: 244 + 12 tests. `spec-tooling` was reused from the first run.

The first run, at 11:58 UTC, failed in two places, neither caused by this ticket:

- The okf-check tests found two endpoints of SPEC-0203, which is in progress in the same checkout, not documented yet. They are now.
- `LoadGenerator.test.ts` sent one request 100 ms late (50 ms are allowed), while the spec tooling tests ran at the same time. Alone and in
  the second run it passed. The generator is unchanged.

The checkout held SPEC-0203's uncommitted changes, so the stack ran with them.


## Follow-ups

- **The note at the step limit of an investigation** says "ask a narrower question or continue", but nothing can be continued: each
  question starts from nothing (`Investigate.tsx`). Either change the text or keep the conversation.
- **No scenario uses `LOSE_ACCEPT`.** The simulator's own tests cover the fault, not what oms-core does with it on the running stack.

## Verdict

Verdict: GOAL MET
