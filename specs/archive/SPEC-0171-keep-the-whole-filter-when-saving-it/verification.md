# Verification — SPEC-0171: Keep the whole filter when saving it

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

All tests are Vitest tests in `oms-ui/frontend/src` (evidence/oms-ui-1.log).

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Every rule comes back after a reload, and both blotters send the same query | savedBlotterState.test.ts "every rule comes back as it was saved"; savedFilters.test.tsx "a reload sends the same query from both blotters" | PASS |
| AC-2 | Two rules on one field and operator are both kept | savedBlotterState.test.ts "two rules on one field and operator are both kept"; savedFilters.test.tsx "both rules are sent after a reload" | PASS |
| AC-3 | A changed upper bound reaches the other blotter, with one load; no load without a change | savedFilters.test.tsx "a changed upper bound reaches the other blotter once"; filterUtils.test.ts "sees a changed upper bound" | PASS |
| AC-4 | The old form still loads, and the next save writes the new one | savedBlotterState.test.ts "reads the old form", "an old range keeps its lower bound"; BlotterStateService.test.ts "the next save writes the new form" | PASS |
| AC-5 | Damaged state opens without a filter or an error, and keeps the columns | savedBlotterState.test.ts "damaged state"; savedFilters.test.tsx "damaged state: …" and "damaged columns: …", each for Live and History | PASS |
| AC-6 | A rule added after a removal is independent | FilterBuilder.test.tsx "a rule added after a removal is independent", "rules added after Clear All are independent" | PASS |
| AC-7 | A reopened date rule shows its local time, and Apply without a change gives the same filter | filterBuilderDates.test.tsx, all 6 tests; both changes to and from daylight saving time are covered | PASS |

## Goal Assessment

A filter now comes back as it was applied, after a reload and between Live and History: both bounds of a range, every rule, in their order. The other blotter
notices a change of the upper bound alone. Filters saved in the old form load. In the Filter Builder each rule has an id of its own, and a reopened date
rule shows its time.

**What cannot be recovered:** the old form never stored an upper bound. An old range loads with its lower bound only, and an old range that had only an upper
bound is left out (design D5). The proposal says so.

**Where the code goes beyond the design:**
- A saved rule without a usable value, and a sort entry without a column or a direction, count as damaged. The design's table checked less.
- The blotters restore the filter, the sort order and the paging also when the saved columns cannot be read.
- `DateTimeService.instantToLocalInput` pads the year to four digits.
- Live saves the first page together with a changed filter, for the reason given in D7.

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract |
| P-02 | Specification before code, generated models only | N/A | No contract or model |
| P-03 | Never edit generated code | N/A | No generated file in the diff |
| P-04 | Contracts evolve compatibly | N/A | No API. The old stored form is still read, and an older oms-ui opens the new one without a filter |
| P-05 | Every state change is recorded in the event log | N/A | No order state |
| P-06 | Kafka only through the transactional outbox | N/A | No messaging |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change |
| P-08 | Concurrency and idempotency are explicit | N/A | Browser state; two tabs behave as before |
| P-09 | Commands and queries stay separate | N/A | No command or query changes |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No transition |
| P-11 | Layering and conventions | PASS | The stored form is known only to the state service and its pure functions |
| P-12 | Jackson 3 only | N/A | No Java |
| P-13 | Errors and validation follow the framework specs | N/A | No server error |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Every AC has a passing test. Some were not seen red first: the component test of a damaged filter, the tests of an unchanged and of a changed date bound, and the spring cases passed at once. A mutation of the date conversion makes the unchanged and changed bound tests fail |
| P-15 | Observability | N/A | Nothing on the server |
| P-16 | Security | PASS | Stored values are checked for their type, and shown as text as before |
| P-17 | Simplicity and dependencies | PASS | No library and no build change |
| P-18 | Modules build standalone | PASS | oms-ui passed its own check |
| P-19 | Documentation follows behaviour | PASS | `admin-ui.md`, FR-031 and `log.md` |

## Reviews

| Review | Ran | Findings |
|---|---|---|
| code-review | yes | 5 |
| security-review | n/a: no security-relevant path is changed | 0 |
| acceptance-review | yes | 4 |

The code review ran three times: 3 findings, then 2 on the repeated review, then none on the last fixes. The acceptance review's verdict is MET.

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | code-review | A saved rule without a usable value was loaded, and counted while it filtered nothing | fixed | Test-first: it now drops the whole filter, as D3 asks; savedBlotterState.test.ts "damaged state" |
| F-2 | code-review | A damaged entry in the saved sort order made History fail on every load | fixed | Test-first: the sort is then empty; savedBlotterState.test.ts "the sort … is empty, and the filter stays" |
| F-3 | code-review | A date that cannot be read came back blank, and Apply then removed the rule | fixed | Test-first: the text stays in the input; filterBuilderDates.test.tsx "a date that cannot be read stays in its input, and in the filter" |
| F-4 | code-review | A readable filter was lost when only the saved columns were damaged | fixed | Test-first: savedFilters.test.tsx "damaged columns: …" and "the filter reaches the other blotter also when no column is shown" |
| F-5 | code-review | A year of two digits came back as an empty input while the rule still applied | fixed | Test-first: filterBuilderDates.test.tsx "a year of two digits is shown, to be corrected" |
| F-6 | acceptance-review | The spring change to daylight saving time had no test | fixed | Two cases added; both passed at once, so it was a gap in the tests and no defect |
| F-7 | acceptance-review | The code is stricter than the design's table | fixed | Named in the Goal Assessment and in the notes of `tasks.md` |
| F-8 | acceptance-review | `DateTimeService.ts` was missing in the files of T-6 | fixed | Added |
| F-9 | acceptance-review | The diff of `log.md` also moves the entries of SPEC-0160 and SPEC-0161 | fixed | Stated here: the commit of SPEC-0168 had put its entry into the middle of a paragraph, and this change puts the paragraph back together |

## Automated Evidence

`evidence/last-run.json`: 2026-12-27 14:54 UTC, result **pass**, policy check 0 errors.

| Module | Command | Exit | Time |
|---|---|---|---|
| oms-ui | `npm --prefix frontend test` | 0 | 136 s |
| oms-ui | `npm --prefix frontend run lint` | 0 | 11 s |
| oms-ui | `./gradlew check` | 0 | 96 s |
| oms-knowledge-base | `node ../tools/okf-check/okf-check.mjs .` | 0 | 3 s |
| oms-knowledge-base | `npm --prefix ../tools/okf-check test` | 0 | 12 s |
| oms-knowledge-base | `node ../tools/okf-check/check-kb-refs.mjs ..` | 0 | 4 s |
| oms-knowledge-base | `node ../tools/docs-check/docs-check.mjs --root ..` | 0 | 5 s |
| oms-knowledge-base | `npm --prefix ../tools/docs-check test` | 0 | 18 s |

The working tree also held changes that do not belong to this ticket: `docker-compose.yml`, `cockpit.yaml`, `CLAUDE.md`, and instructions for AI agents, among
them pages in `oms-knowledge-base/delivery/`.

## Follow-ups

None.

## Verdict

Verdict: GOAL MET
