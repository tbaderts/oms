# Verification — SPEC-0153: Ask for design approval and allow requesting changes

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

All tests are in `specs/tools/spec.test.mjs` and ran in the latest `spec verify`
(`evidence/spec-tooling-1.log`: 49 tests, 49 pass, 0 fail, 0 skipped; the SPEC-0153 group is tests
35 to 49). I read each test against its criterion's *then* clause.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | With oms's approvals, a passing design gate exits 3 and waits; approve moves to plan | `the design stage stops for approval (SPEC-0153 AC-1)` (ok 35): asserts `approvals.design === true` in oms's config, exit 3, `status: design`, `awaiting: design`, the log line, then `plan` after approve. `a reopened design needs approval again (SPEC-0153 AC-1, review)` (ok 42). Observed live: this ticket's own design stopped at 08:56 and moved on at the 09:04 approval (ticket log) | PASS |
| AC-2 | `request-changes` on an awaiting proposal or design: exit 0, wait cleared, stage kept and not approved, log line | `request-changes clears the wait and keeps the stage (SPEC-0153 AC-2)` (ok 36), for both stages, with the exact log line; `a stage without a document is named without "undefined" (SPEC-0153 AC-2, review)` (ok 41) | PASS |
| AC-3 | Status and JSON show the feedback until the stage is resubmitted | `status and json show the feedback until the stage is resubmitted (SPEC-0153 AC-3)` (ok 37): the status line, the full `Next:` text, `changesRequested` deep-equal in `status --json` and `list --json`, then `null` in both and no front-matter key after `advance` exits 3. Also ok 38 (odd feedback text), ok 39 (reopen and withdraw), ok 40 (blocked ticket, hand-edited ticket) | PASS |
| AC-4 | A running `spec wait` returns with stage and feedback | `a running wait returns with the feedback (SPEC-0153 AC-4)` (ok 43): a real asynchronous wait exits 0 with `now design (changes requested).` and the log line | PASS |
| AC-5 | Refused when not awaiting, blocked, done or without feedback; `ticket.md` unchanged | `request-changes refuses a ticket that is not awaiting, and empty feedback (SPEC-0153 AC-5)` (ok 44): five cases, each exit 1 with its reason and the file text identical before and after | PASS |
| AC-6 | The PreToolUse hook denies the command to agents; note, status and advance stay allowed | `the hook reserves request-changes for humans (SPEC-0153 AC-6)` (ok 45). Observed live: the hook denied a shell command of the reviewer that contained the command text | PASS |
| AC-7 | The Stop hook holds an autopilot ticket after changes were requested and releases it when it awaits again | `the stop hook holds a ticket again after changes were requested (SPEC-0153 AC-7)` (ok 46): exit 0, then exit 2 naming ticket, stage and feedback, then exit 0 | PASS |
| AC-8 | README and skills describe design approval and requesting changes | `README and skills describe design approval and request-changes (SPEC-0153 AC-8)` (ok 47): the command, the section heading, the hook table row and the default approvals in the README; "changes requested on … revise … advance" in spec-run, spec-design and spec-propose; both approval stops in spec-new | PASS |
| AC-9 | Both sibling repositories have the current engine and `approvals.design: true` | `developer-cockpit asks for design approval and has the current engine (SPEC-0153 AC-9)` (ok 48) and the same for knowledge-server (ok 49); neither was skipped | PASS |

## Goal Assessment

The goal has two halves.

**"Ask for approval of the design like on the proposal … instead of being blocked by the agent."**
Met. The requester had already set `approvals.design: true` in oms (commit 7abc73b) before this
ticket was implemented, so this ticket's own design was the first to stop as "awaiting approval"
(ticket log, 08:56 to 09:04). What this ticket adds is the test that pins the setting, the same
setting in developer-cockpit and knowledge-server, and skills and documents that tell agents not
to block a design for review. One honest note: I blocked this ticket's design for review once
more before noticing the setting was already on, which cost the requester a second click. The
standing note that made agents do this (the Claude memory entry behind the 56 of 57 holds) is
rewritten.

**"Give the requester a way to send a stage back with feedback."** Met at the command line:
`spec request-changes <id> "<feedback>"` keeps the ticket at its stage, keeps earlier approvals,
wakes a waiting agent with the feedback and shows it until the stage is resubmitted.

Gap, left out on purpose: the requester mostly works in the developer cockpit, and its Request
changes button is DC-0011, not this ticket. Until that is built, sending a stage back means a
terminal command. The proposal declared this out of scope and the requester approved it.

Not part of the goal and unchanged: approvals do not depend on the ticket type, so a `chore` also
stops for design approval.

## Policy Review

Reviewed against the diff (`git diff HEAD`, the tree holds only this ticket) and the uncommitted
changes in the two sibling repositories.

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | no contract touched; spec tooling only |
| P-02 | Specification before code, generated models only | N/A | no OpenAPI or Avro model involved |
| P-03 | Never edit generated code | N/A | no generated code touched |
| P-04 | Contracts evolve compatibly | N/A | no API or Avro contract. The CLI's JSON gains `changesRequested`; no exit code changed; the cockpit reads named keys only |
| P-05 | Every state change is recorded in the event log | N/A | no order state; the ticket log records each request with stage, user and feedback |
| P-06 | Kafka only through the transactional outbox | N/A | no Kafka |
| P-07 | Schema changes through new Liquibase changesets | N/A | no database |
| P-08 | Concurrency and idempotency are explicit | N/A | single-user CLI writing one ticket file per command |
| P-09 | Commands and queries stay separate | N/A | no OMS API |
| P-10 | State transitions go through the state machine and task pipeline | N/A | no order state machine; the ticket transition is enforced in `cmdRequestChanges` and tested (AC-2, AC-5) |
| P-11 | Layering and conventions | PASS | |
| P-12 | Jackson 3 only | N/A | Node.js tooling, no Java |
| P-13 | Errors and validation follow the framework specs | N/A | no OMS error responses; refusals use the CLI's `fail` (stderr, exit 1) |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | |
| P-15 | Observability | N/A | CLI, no service logging or metrics |
| P-16 | Security | PASS | |
| P-17 | Simplicity and dependencies | PASS | |
| P-18 | Modules build standalone | PASS | |
| P-19 | Documentation follows behaviour | PASS | |

Notes on the PASS rows: the tests were written and seen failing before the engine change (AC-1
passed from the start, because the setting was already committed). No dependency or config key was
added. `node --test` in `specs/tools` passes, including the sibling install checks. The
knowledge-base overview, `specs/README.md`, `specs/docs` and four skills describe the new behaviour.

## Independent Review

The `spec-reviewer` agent reviewed twice.

**Round 1: verdict MET, one major and ten minor findings.** The ticket was reopened at implement.

| # | Finding | Resolution |
|---|---|---|
| 1 (major) | The existing test `oms config keeps SPEC ids and an unchanged list (SPEC-0086 AC-1)`, which I had adjusted for the new JSON field, asserted `changesRequested === null` for every live ticket. Using the new command on any oms ticket would have turned the engine tests and CI red | Fixed: it asserts null exactly when the ticket has no outstanding feedback |
| 2 | No test for clearing in reopen and withdraw, the wait suffix, odd feedback text, or a reopened design | Fixed: four new tests (ok 38, 39, 40, 42) and a tighter AC-4 |
| 3 | A lone carriage return or Unicode line separator in the feedback cut the front-matter value | Fixed: all line breaks are flattened; tested in ok 38 |
| 4 | Feedback written as a list (`[a,b]`) is shown normalised (`[a, b]`) | Accepted and recorded in design.md; the log line keeps the original |
| 5 | A stage without a document (implement) was named `undefined` in two messages | Fixed (`stageWork`); tested in ok 41 |
| 6 | `cmdAdvance` did not save the cleared feedback when `awaiting` was already set, unlike the design | Fixed; tested in ok 40 with a hand-edited ticket |
| 7 | The `spec-new` skill still named only the proposal approval | Fixed and installed into both siblings |
| 8 | `specs/docs/01-spec-driven-process.md`, `02-adoption-guide.md` and both sibling READMEs described proposal-only approval | Fixed. The sibling READMEs are now copies of oms's, which reverses a design decision (recorded there) |
| 9 | Two assertions proved less than their criterion (AC-3 stage name, AC-8 skill text) | Fixed: both now match the full sentence |
| 10 | The hook matches the reserved command text anywhere in a shell command, so a heredoc or commit message that quotes it is denied | Not changed: the same holds for approve and withdraw. Follow-up |
| 11 | Unquoted feedback with a `--word` inside loses words | Not changed: `block` and `note` behave the same. Follow-up |

**Round 2: verdict MET, nothing new.** AC-8 moved from WEAK to PROVEN, P-14 and P-19 from doubtful to
PASS. The reviewer re-ran the SPEC-0153 group and the SPEC-0086 AC-1 tests (19 of 19) and the hook
registration check (7 of 7), and confirmed `install --check` exits 0 for both siblings.

## Automated Evidence

`evidence/last-run.json`, run 2026-12-18 13:19 UTC on the final code, result **pass**, fresh
(fingerprint `0ffa454cd76ea97f`). Policy check: 0 errors, 0 warnings.

| Module | Command | Exit | Time |
|---|---|---|---|
| spec-tooling | `node --test` (49 tests) | 0 | 79 s |
| oms-knowledge-base | `node ../tools/okf-check/okf-check.mjs .` | 0 | 2 s |
| oms-knowledge-base | `npm --prefix ../tools/okf-check test` | 0 | 21 s |
| oms-knowledge-base | `node ../tools/okf-check/check-kb-refs.mjs ..` | 0 | 1 s |
| oms-knowledge-base | `node ../tools/docs-check/docs-check.mjs --root ..` | 0 | 1 s |
| oms-knowledge-base | `npm --prefix ../tools/docs-check test` | 0 | 7 s |

Outside `spec verify`: `node --test tools/spec-hooks/check-hooks.test.mjs` passes (7 tests).

## Follow-ups

- **DC-0011** (filed): the cockpit's Request changes button; until then the command is terminal-only.
- **Hook pattern** (review finding 10): the reserved-command rule matches the text anywhere in a
  shell command. Fits SPEC-0157, which already reworks the hooks.
- **Flags inside free text** (finding 11): `request-changes`, `block` and `note` drop a `--word`
  from unquoted text. Not ticketed.
- **`tools/spec-hooks/check-hooks.test.mjs`** covers approve and withdraw through the registered
  hook command, not `request-changes`. Not ticketed.
- **CLAUDE.md** ("Never run `spec approve`") does not name `spec request-changes`. Not changed here.
- **Approvals by ticket type** (deferred in the proposal): decide once `spec stats` (SPEC-0160)
  shows what the design approval costs on small tickets.
- **Commits**: the changes in developer-cockpit and knowledge-server (engine, four skills, README,
  `approvals.design`) are uncommitted there, as are the oms changes.

## Verdict

Verdict: GOAL MET
