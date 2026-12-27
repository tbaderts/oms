# Verification — SPEC-0125: Show order executions in an ag-grid table

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Test files are under `oms-ui/frontend/src/`. They all ran and passed in the latest `spec verify`
(`evidence/oms-ui-1.log`: 53 files, 436 tests, 0 failed, 0 skipped).

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Three tabs on an order; no fetch until Executions is selected; an execution has no tabs | `components/DetailModal.test.tsx` › "order details offer Details, History and Executions; executions fetched only when selected", "an execution's details have no tabs" | PASS |
| AC-2 | Child → `orderId=O1`, root → `rootOrderId=C1`; `transactTime,ASC`; size 500 | `services/OMSApiService.test.ts` › "getOrderExecutions filters a child order by orderId and a root order by rootOrderId" (child; root as itself, absent, null) | PASS |
| AC-3 | Three grid rows, oldest first, columns and blotter formatting | `components/OrderExecutions.test.tsx` › "shows the executions in an ag-grid, oldest first, formatted like the blotters" (rows in response order, the 10 column fields and header names, `1,000`, `170.01`, `Trade`, transactTime equal to `dateTimeService.formatForDisplay`, right-aligned); `theme/gridModules.test.tsx` › "the order executions configuration needs no other module" (real grid, no #200) | PASS |
| AC-4 | A click or Enter opens "Execution details" over the order | `OrderExecutions.test.tsx` › "a click or Enter on a row opens the execution detail over the order"; the real-grid check counts one `onRowClicked` and one Enter `onCellKeyDown` from DOM events | PASS |
| AC-5 | Escape closes only the execution detail, then the order | `DetailModal.test.tsx` › "Escape closes the execution detail first, then the order detail" (the Executions tab stays selected); `hooks/useKeyboard.test.tsx` › "only the topmost shown dialog closes on Escape" (a hidden dialog is skipped) | PASS |
| AC-6 | "No executions for this order" and no grid | `OrderExecutions.test.tsx` › "an order without executions says so" | PASS |
| AC-7 | Error and Retry; Retry reloads; Details still works | `OrderExecutions.test.tsx` › "a failed load shows the error and Retry reloads", "Refresh reloads the executions"; `DetailModal.test.tsx` › "Details still works when executions fail" | PASS |
| AC-8 | "Showing the first 500 of 750 executions" | `OrderExecutions.test.tsx` › "says when only the first 500 are shown", "has no note when every execution is shown" | PASS |
| AC-9 | Existing tests pass; Details and History unchanged | Whole suite green (`evidence/oms-ui-1.log`), including the existing `DetailModal` history tests, `OrderHistory`, `Blotter`, `StreamingBlotter`, `App.*` and `useKeyboard` tests, none of them changed; `gradlew check` (`evidence/oms-ui-2.log`) | PASS |

## Goal Assessment

The goal is "display executions in an ag-grid table" on the order detail screen, and "clicking on an
execution should open it in execution-detail screen".
- **The table.** The order detail now has an Executions tab with an AG Grid of the order's fills,
  formatted like the blotters.
- **Client orders.** A client order's fills sit on its market orders, so the tab shows them through
  the rootOrderId rule; filtering on orderId alone would have shown it an empty grid.
- **The click.** A click, or Enter, opens the existing execution detail modal over the order's.
  Escape steps back one dialog at a time.

**Left out on purpose:**
- live updates while the tab is open (it is a snapshot, like History);
- paging past 500 fills (there is a note instead);
- metamodel-driven columns.

**Not checked:** there was no manual check in a running browser. The real-grid jsdom test covers
module registration, the click and Enter.

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | no contract touched |
| P-02 | Specification before code, generated models only | PASS | uses the specified `/executions/search` filters `orderId` and `rootOrderId`, sort and size; the `Execution` type is unchanged |
| P-03 | Never edit generated code | PASS | no generated file in the diff |
| P-04 | Contracts evolve compatibly | N/A | no contract change |
| P-05 | Every state change is recorded in the event log | N/A | read-only UI |
| P-06 | Kafka only through the transactional outbox | N/A | no messaging |
| P-07 | Schema changes through new Liquibase changesets | N/A | no database |
| P-08 | Concurrency and idempotency are explicit | N/A | read-only GET; a stale response after unmount or a retry is dropped (`current` flag) |
| P-09 | Commands and queries stay separate | PASS | reads only `/api/query/**` |
| P-10 | State transitions go through the state machine and task pipeline | N/A | no state change |
| P-11 | Layering and conventions | PASS | the API call is in `OMSApiService`, the component in `components/` following `OrderHistory`, and the keyboard logic in `hooks/useKeyboard.ts`; `ID_COLUMN_WIDTH` moved to `fieldFormat.ts` (re-exported) so components avoid the mocked service |
| P-12 | Jackson 3 only | N/A | frontend only |
| P-13 | Errors and validation follow the framework specs | PASS | a request error is shown with Retry; nothing is swallowed |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | the table above; the tests were written before the code (tasks.md Notes) |
| P-15 | Observability | N/A | no backend flow |
| P-16 | Security | PASS | the existing bearer client and account entitlements apply; the only new input is the order's own id as a filter value |
| P-17 | Simplicity and dependencies | PASS | no new dependency. The R10 warning on `docker-compose.yml` is SPEC-0124's uncommitted change, not this ticket's |
| P-18 | Modules build standalone | PASS | the oms-ui and KB verify commands pass on their own |
| P-19 | Documentation follows behaviour | PASS | `ui/admin-ui.md` (§7 keyboard, §8 tabs and the Executions tab, endpoints) and `capabilities/admin-ui.md` updated; okf-check 0 errors |

## Independent Review

The spec-reviewer agent concluded **MET**: every AC proven, and no policy violation. It also
checked that executions carry `rootOrderId = coalesce(root, self)` in oms-core, so the root filter
really returns a tree, and that AG Grid does not swallow Escape on cells.

Its six minor findings:
1. **verification.md unfilled.** Fixed: this document.
2. **No Refresh once loaded, though the proposal says "Retry/Refresh reloads it".** Fixed:
   implement was reopened (T-11), and the tab got a **Refresh** button with the test "Refresh
   reloads the executions". The rows stay in view while it loads.
3. **AC-3 test loose on dates and headers.** Fixed: it now asserts the header names and
   transactTime equal to `dateTimeService.formatForDisplay`.
4. **The grid's headers sort and filter, although the order is oldest first.** Kept, as designed
   (`HISTORY_DEFAULT_COL_DEF`), and now stated in `ui/admin-ui.md`: a header click re-sorts the
   loaded rows in the browser.
5. **The verify evidence has no `npm run lint`.** tsc runs inside gradle's buildReact. The full
   lint ran in T-8 (0 errors), and lint on the changed files after T-11 is clean. Adding lint to
   the oms-ui verify commands is a follow-up, since it changes `specs/config.json`.
6. **The nested modal is not portalled** (speculative). It is fine today: the order modal's only
   transform is a non-persisting animation, so the fixed overlay covers the viewport. Recorded as a
   follow-up.

## Automated Evidence

`evidence/last-run.json`, run 2026-12-14T17:30Z, result **pass**, modules oms-ui and
oms-knowledge-base.

| Module | Command | Exit code |
|---|---|---|
| oms-ui | `npm test` | 0 (53 files, 436 tests) |
| oms-ui | `gradlew check` | 0 |
| oms-knowledge-base | okf-check | 0 |
| oms-knowledge-base | okf-check tests | 0 |
| oms-knowledge-base | check-kb-refs | 0 |
| oms-knowledge-base | docs-check | 0 |
| oms-knowledge-base | docs-check tests | 0 |

The policy check found 0 errors and 1 warning (R10, from SPEC-0124's `docker-compose.yml`; see
P-17).

## Follow-ups

- Add `npm run lint` to the oms-ui verify commands in `specs/config.json` (review finding 5).
- Render stacked dialogs through a portal, or add a browser test of the visual stacking, if
  `.detail-modal` ever gets a persistent transform, filter or contain (review finding 6).
- Optional: live updates of the Executions tab while it is open (out of scope here).

## Verdict

Verdict: GOAL MET
