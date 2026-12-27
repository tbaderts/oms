# Verification — SPEC-0132: Replace ag-grid column filters with stream filters

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

All test files are under `oms-ui/frontend/src/`. Each one ran and passed, with nothing skipped, in
`evidence/oms-ui-1.log` (61 files, 498 tests).

## Acceptance Criteria Results

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | No column filter or header filter button in History or Live | `services/ColumnConfigService.test.ts` › "no blotter column has a filter (SPEC-0132)": every column of both entities, across every field type, has `filter === false` and no `filterParams` or `filterValueGetter`. `theme/gridOptions.test.ts` › "blotter defaults enable no filter". `theme/gridModules.test.tsx` › history and live configuration (Order, Execution): a real grid renders no `.ag-header-cell-filter-button` or `.ag-header-cell-menu-button`. A probe showed that a grid with filters on renders two, so the check can fail. `components/Blotter.test.tsx` › "passes no onFilterChanged to the grid". (evidence/oms-ui-1.log) | PASS |
| AC-2 | Live: every streamed row shown, no client-side filter | `theme/gridModules.test.tsx` › "the live configuration needs no other module" (Order, Execution): after `applyTransaction` adds the rows and `setFilterModel` is attempted, `isAnyFilterPresent()` is false and all three rows are shown, sorted. (evidence/oms-ui-1.log) | PASS |
| AC-3 | Filter Builder filters still reach the query API and the stream | `components/Blotter.test.tsx` › "sends Filter Builder filters to the order search (SPEC-0132)" (through the dialog UI) and "sends its filters to the execution search". `components/StreamingBlotter.test.tsx` › "subscribes with the Filter Builder's filters (SPEC-0132)": saved filters, then new ones applied through the dialog, go to `convertToStreamFilter`. `services/RSocketStreamingService.test.ts` existing mapping tests. (evidence/oms-ui-1.log) | PASS |
| AC-4 | Today offered only for date fields; no value input; counts as active | `components/FilterBuilder.test.tsx` › "offers Today only for date fields" (transactTime yes, symbol and side no) and "a Today rule has no value input and counts as active": no Value inputs, "1 active", and Apply gives `{transactTime, __today, today}`. Also "leaving Today for another operator asks for a value again". (evidence/oms-ui-1.log) | PASS |
| AC-5 | Today sent as the local day's midnights, History and Live, DST-safe | `services/dateFilter.test.ts` › todayBounds (local midnights, month and year end), "a spring-forward day spans 23 hours" and "a fall-back day spans 25 hours" (TZ=Europe/Zurich), resolveRelativeFilters (order kept). `services/OMSApiService.test.ts` › "getOrders sends a Today filter as the local day's bounds" (`transactTime__gte`/`__lt`, no `__today` param). `services/RSocketStreamingService.test.ts` › "convertToStreamFilter sends Today as GTE and LT". (evidence/oms-ui-1.log) | PASS |
| AC-6 | A saved Today means the day it is restored, not fixed instants | `services/filterUtils.test.ts` › "a Today filter is saved as the operator, not instants" (`{transactTime__today: 'today'}` round-trips). `services/OMSApiService.test.ts` › "a restored Today filter means the day it is sent": the same condition sent on 15 and 16 Dec gives each day's bounds. `components/Blotter.test.tsx` › "counts a saved Today filter as one filter": the restored condition reaches the API service unresolved. (evidence/oms-ui-1.log) | PASS |
| AC-7 | Reopened Filter Builder shows Today; the filter count includes it | `components/FilterBuilder.test.tsx` › "reopens a Today filter as the Today operator" (field transactTime, operator Today, no value input, "1 active"). `components/Blotter.test.tsx` › "counts a saved Today filter as one filter" (toolbar badge "1"). (evidence/oms-ui-1.log) | PASS |

## Goal Assessment

Goal: "disable the filters in ag-grid, as the community version only support client side
filtering. we use the filters feature/button with filters applied on the data stream coming from
backend. in the filters, we also want to have the ability of filtering for today, without having to
apply range".

- **Column filters disabled:**
  - The History and Live blotter columns no longer offer any AG Grid filter: no column definition
    enables one, and no header button renders.
  - The History blotter's `onFilterChanged`, which overwrote the Filter Builder's filters, is gone.
- **The Filters button is the only filter, applied on the backend:**
  - The Live blotter sends it with the stream subscription.
  - The History blotter sends it to the query API.
- **Today without a range:** date fields offer a Today operator with no value input. It is sent
  as the local day's bounds and stays relative when saved.

Deliberately left out, all recorded in the approved proposal:
- The order-detail Fills grid keeps its column filters. It holds every fill of its order, so
  client-side filtering there is complete.
- A Live blotter left open over midnight does not switch to the new day until it resubscribes.
- Other relative dates are not covered.

None of these contradicts the goal's reason: client-side filtering of an incomplete data set.

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract file touched. |
| P-02 | Specification before code, generated models only | PASS | The ACs were approved before code. No hand-written copy of a generated model; `FilterCondition` is an existing UI type. |
| P-03 | Never edit generated code | PASS | No generated file in the diff. |
| P-04 | Contracts evolve compatibly | N/A | No contract change. The backends get only `__gte`/`__lt` and `GTE`/`LT`, which they already accept. |
| P-05 | Every state change is recorded in the event log | N/A | UI filtering only. |
| P-06 | Kafka only through the transactional outbox | N/A | No Kafka code. |
| P-07 | Schema changes through new Liquibase changesets | N/A | No database change. |
| P-08 | Concurrency and idempotency are explicit | N/A | No server writes or consumers. |
| P-09 | Commands and queries stay separate | PASS | Filters go only to the query API and the stream subscription. |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No state transitions. |
| P-11 | Layering and conventions | PASS | The resolution sits in the two existing service boundary methods. It follows the local-midnight rule `dateFilter.ts` already had. Components hold no date arithmetic. |
| P-12 | Jackson 3 only | N/A | No Java code. |
| P-13 | Errors and validation follow the framework specs | N/A | No API error path changed. |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Each new test was run red before its implementation (T-1 to T-3, T-5 to T-7, T-9). Every AC maps to passing tests (table above). |
| P-15 | Observability | N/A | UI-only change with no new flow. No logging was added. |
| P-16 | Security | PASS | No secrets. Filters still go through the authenticated query API and stream. Entitlement filtering is untouched. |
| P-17 | Simplicity and dependencies | PASS | No new dependency or build change. The diff removes the AG Grid date filter conversion, `getFilterType` and the header filter handler. |
| P-18 | Modules build standalone | PASS | `npm test`, `npm run lint` and the Gradle check of oms-ui pass, as do the KB checks (`evidence/last-run.json`). |
| P-19 | Documentation follows behaviour | PASS | `ui/admin-ui.md` (Dynamic Filtering, Filter Builder Today, event handlers, Fills grid) and `ui/design-system.md` (grid modules) are updated. okf-check reports 0 errors. |

## Independent Review

The spec-reviewer agent's verdict was **MET**, with no blocking findings. It re-ran the 8 relevant
test files verbosely (83 tests passed) and judged all seven ACs proven.

1. **[minor] Stale filter flow diagram in `ui/admin-ui.md`** ("4. Filter Application Flow" still
   showed AG Grid `onFilterChanged`). **Fixed:** the diagram now shows the actual flow: User →
   FilterBuilder → Blotter `onApply` → OMSApiService, with `resolveRelativeFilters` turning Today into
   `__gte`/`__lt`.
2. **[minor] "Shown again" does not resubscribe** when the filters are unchanged.
   `StreamingBlotter` applies saved filters on activation only when they differ (SPEC-0056), and
   `__today` always compares equal. **Fixed in the docs:** `admin-ui.md` and design.md Approach step
   4 now list only filter change, reconnect and the Include Snapshot toggle as resubscribe points,
   and say that switching back with unchanged filters keeps the bounds. The proposal's Open
   Questions example "switching modes" was wrong in the same way. That item is out of scope (no
   midnight rollover), so behaviour is not affected. It is noted here rather than reopening the
   approved proposal.
3. **[minor] The header-button check had no positive control.** **Fixed:** the Fills grid scenario in
   `gridModules.test.tsx` now fails if the same selector finds no header filter button while column
   filters are on. It passes, so the blotters' negative check can be trusted.
4. **[minor, accepted in design] Today plus another `__gte`/`__lt` on the same field** collide on one
   query key in History, while Live ANDs both. This existing duplicate-key behaviour is named in
   design.md Risks. Not changed; added to Follow-ups.
5. **[note] verification.md was unfilled** when the reviewer looked. It is completed now.

Evidence was re-run after fixes 1 to 3 (see Automated Evidence).

## Automated Evidence

`evidence/last-run.json`: ran 2026-12-15T15:09:54.097Z (after the review fixes), result `pass`, modules oms-ui and
oms-knowledge-base. The policy check (changes since main, merge-base 3310b694) has no errors and
no warnings.

| Module | Command | Exit | Log |
|---|---|---|---|
| oms-ui | `npm test` (61 files, 498 tests) | 0 | evidence/oms-ui-1.log |
| oms-ui | `npm run lint` (0 errors; 8 existing hook-dependency warnings) | 0 | evidence/oms-ui-2.log |
| oms-ui | `gradlew -p .. check` | 0 | evidence/oms-ui-3.log |
| oms-knowledge-base | `okf-check.mjs .` | 0 | evidence/oms-knowledge-base-1.log |
| oms-knowledge-base | okf-check tests | 0 | evidence/oms-knowledge-base-2.log |
| oms-knowledge-base | `check-kb-refs.mjs` | 0 | evidence/oms-knowledge-base-3.log |
| oms-knowledge-base | `docs-check.mjs` | 0 | evidence/oms-knowledge-base-4.log |
| oms-knowledge-base | docs-check tests | 0 | evidence/oms-knowledge-base-5.log |

## Follow-ups

- Make a same-field Today combined with `__gte`/`__lt` consistent between History and Live. The
  query parameters keep only one value per key, while the stream ANDs both conditions (reviewer
  finding 4).
- Optional: a Live blotter left open over midnight could resubscribe at local midnight, so that a
  Today filter moves to the new day without a user action. This was out of scope by agreement.

## Verdict

Verdict: GOAL MET
