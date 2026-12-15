# Verification — SPEC-0131: Tidy order detail tabs and execution display

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Tabs Details, Executions, History; Details selected | `DetailModal.test.tsx` › "an order's tabs are Details, Executions, History, with Details selected": tab names in DOM order, `aria-selected` true only on Details, panels in the same order (evidence/oms-ui-1.log) | PASS |
| AC-2 | Loaded fills newest first; query asks `transactTime,DESC` | `OrderExecutions.test.tsx` › "shows the executions in an ag-grid, newest first, formatted like the blotters" (page arrives t2,t1,t3; grid gets t3,t2,t1; caption "Executions, newest first"); `OMSApiService.test.ts` › getOrderExecutions (request `sort: 'transactTime,DESC'`) | PASS |
| AC-3 | Streamed fill takes its place, newest on top | `OrderExecutions.test.tsx` › "a streamed fill takes its place, newest on top": loaded t1,t3; streamed t4 → E-4,E-3,E-1; streamed t2 → E-4,E-3,E-2,E-1. The SPEC-0128 live tests were updated to the new order and pass | PASS |
| AC-4 | Symbol column after Order ID, cell `AAPL` | `OrderExecutions.test.tsx` › "has a Symbol column after Order ID showing the fill's symbol" (position, header, no formatter or getter, row value `AAPL`); the column list assertion in the first test includes it; `theme/gridModules.test.tsx` runs the real grid over the new columns | PASS |
| AC-5 | Executions blotter shows Symbol, REST and live, default layout | `ExecutionBlotterSymbol.test.tsx` › "the REST executions blotter shows the symbol" and › "the live executions blotter shows the symbol": real `ColumnConfigService` over oms-core's default columns; a plain, visible Symbol column; the row has `AAPL`; no history-only note. Mutation check: without `symbol` in the default columns both tests fail | PASS |
| AC-6 | oms-ui verify commands pass | `spec verify`: npm test (60 files, 491 tests), lint, Gradle check, all exit 0 (evidence/oms-ui-1..3.log) | PASS |

## Goal Assessment

The goal asked for three things in oms-ui:
- order detail tabs Details, Executions, History: done (AC-1);
- the Executions tab sorted by transact time, newest on top: done, both for loaded and for live
  fills, and the query asks for the newest so a long list keeps the latest (AC-2, AC-3);
- the symbol shown for executions in the blotter and in the order detail: the order detail's tab
  gains a Symbol column (AC-4). The executions blotter already had Symbol in oms-core's default
  layout (SPEC-0069); this ticket pins it in both modes (AC-5).

Gap to name honestly: if the requester's own executions blotter does not show Symbol, it is a saved
column layout from before that column; it is not changed (proposal decision, approved). The column
selector adds it back.

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | no contract change |
| P-02 | Specification before code, generated models only | N/A | no API or model change |
| P-03 | Never edit generated code | PASS | nothing generated touched |
| P-04 | Contracts evolve compatibly | N/A | uses the existing `sort` of the executions search |
| P-05 | Every state change is recorded in the event log | N/A | UI only |
| P-06 | Kafka only through the transactional outbox | N/A | no messaging |
| P-07 | Schema changes through new Liquibase changesets | N/A | no schema |
| P-08 | Concurrency and idempotency are explicit | N/A | no writes |
| P-09 | Commands and queries stay separate | N/A | read-only UI |
| P-10 | State transitions go through the state machine and task pipeline | N/A | no transitions |
| P-11 | Layering and conventions | PASS | components keep using `OMSApiService` and the shared column helpers |
| P-12 | Jackson 3 only | N/A | no Java change |
| P-13 | Errors and validation follow the framework specs | N/A | unchanged |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | AC-1..4 tests ran red first; AC-5 pins existing behaviour and was mutation-checked |
| P-15 | Observability | N/A | no new flow |
| P-16 | Security | N/A | no new data or access |
| P-17 | Simplicity and dependencies | PASS | a comparator, a column, a tab reorder; no dependency |
| P-18 | Modules build standalone | PASS | oms-ui verify ran standalone |
| P-19 | Documentation follows behaviour | PASS | `ui/admin-ui.md`: tab order, newest first, DESC query, Symbol column, truncation note; okf-check 0 errors |

## Independent Review

spec-reviewer verdict: **MET**, every AC proven, every policy PASS or N/A, no blocking or major
findings. Minor findings:

1. SPEC-0131's edits share files with the uncommitted SPEC-0127 and SPEC-0128 work
   (`DetailModal.tsx`, `OrderExecutions.tsx`); AC-3's live placement builds on SPEC-0128's
   `upsert` and `fakeLiveStream`. **Accepted:** a commit-order matter, not a defect. Commit
   SPEC-0127 and SPEC-0128 before, or together with, SPEC-0131 (recorded under Follow-ups).
2. `ExecutionBlotterSymbol.test.tsx` holds a copy of oms-core's default columns, so it would not
   notice oms-core dropping `symbol`. **Accepted as designed:** the copy is labelled, and oms-core's
   `MetamodelServiceTest` pins the original; the same pattern as `ExecutionMessageMapperTest`.
3. An update to a known fill is merged in place without re-sorting, so a changed `transactTime`
   would leave it out of order until Refresh. **Rejected for now:** no path changes a fill's
   `transactTime` (a correction is a new `execId`, placed by `upsert`); recorded as a follow-up
   should one appear.
4. verification.md was unfilled at review time. **Fixed:** this document.

## Automated Evidence

`evidence/last-run.json`: result **pass**, policy check PASS (changes since main, merge-base
3310b694). oms-ui: `npm test` exit 0 (60 files, 491 tests), `npm run lint` exit 0, Gradle `check`
exit 0 (evidence/oms-ui-1..3.log).

## Follow-ups

- Commit order: SPEC-0127 and SPEC-0128 before or with SPEC-0131 (shared files, AC-3 builds on
  SPEC-0128's live upsert).
- If a fill's `transactTime` can ever change by update, re-sort on merge in `OrderExecutions.upsert`.

## Verdict

Verdict: GOAL MET
