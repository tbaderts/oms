# Design — SPEC-0132: Replace ag-grid column filters with stream filters

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

All paths below are under `oms-ui/frontend/src/` unless stated otherwise.

## Context

The blotters get column filters from two places:

- `services/ColumnConfigService.ts#createColumnDef` sets `filter: this.getFilterType(field)` on every
  metamodel column (`agNumberColumnFilter`, `agDateColumnFilter`, otherwise `agTextColumnFilter`).
  It also adds `filterParams = DATE_FILTER_PARAMS` to date columns and a Yes/No
  `filterValueGetter` to boolean columns (SPEC-0060). The `notices` column already sets
  `filter: false` (SPEC-0094).
- `theme/gridOptions.ts`: `HISTORY_DEFAULT_COL_DEF = { sortable, filter: true, resizable }`.
  `LIVE_DEFAULT_COL_DEF` extends it. `HISTORY_DEFAULT_COL_DEF` is also the default of the order
  detail Fills grid (`components/OrderExecutions.tsx`, SPEC-0125), whose number columns ask for
  `agNumberColumnFilter`.

What each blotter does with them:

- `components/Blotter.tsx` (History): `onFilterChanged` turns the AG Grid filter model into
  `FilterCondition[]` (dates through `services/dateFilter.ts#dateFilterToConditions`) and calls
  `setFilters`. That replaces whatever the Filter Builder applied. `loadData` sends `filters` to
  `OMSApiService.getOrders/getExecutions`, and `buildQueryParams` turns each condition into a
  `field+operation` query parameter.
- `components/StreamingBlotter.tsx` (Live): no `onFilterChanged`, so a header filter filters only
  the rows the grid holds. The subscription effect sends `filters` (Filter Builder only) through
  `RSocketStreamingService#convertToStreamFilter`, which maps `__gte`→`GTE`, `__lt`→`LT`, and so on.
- `components/FilterBuilder.tsx`: rules of field + operator + value. Operators come from
  `allOperators`, filtered by field type. `handleApply` drops rules without a value and turns
  `datetime-local` values into instants (`dateTimeService.localInputToInstant`).
- Saved state: `services/filterUtils.ts` saves `{ [field+operation]: value }` and splits a key back
  on its `__op` suffix. It is shared by both modes (SPEC-0056).
- Toolbar count: `BlotterToolbar filterCount={filters.length}`.
- `theme/gridModules.ts` registers `TextFilterModule`, `NumberFilterModule` and `DateFilterModule`.
  `theme/gridModules.test.tsx` runs real grids with them and checks that every listed module is
  needed.
- Backend: oms-core's query API and oms-streaming-service's `FilterService` both compare ISO-8601
  instants with gte/lt (`dateFilter.ts` header, `FilterService#compare`, `Instant.parse`). Neither
  changes.

Closest existing example: `services/dateFilter.ts#dateFilterToConditions`, which already turns a
local calendar day into `__gte`/`__lt` instants of its local midnights. Today follows the same rule.
Knowledge base read: `oms-knowledge-base/ui/admin-ui.md` (Dynamic Filtering, Filter Builder, Live
blotter, state persistence).

## Approach

1. **No column filters on the blotters.**
   - `ColumnConfigService#createColumnDef` sets `filter: false` for every column. It drops
     `getFilterType`, the date `filterParams` and the boolean `filterValueGetter`, which only served
     the filters. The notices special case keeps `filter: false`, which is now redundant; its comment
     is updated.
   - `gridOptions.ts`: `HISTORY_DEFAULT_COL_DEF = { sortable: true, filter: false, resizable: true }`.
     `LIVE_DEFAULT_COL_DEF` follows from it.
   - A new `FILLS_DEFAULT_COL_DEF = { sortable: true, filter: true, resizable: true }` is used by
     `OrderExecutions.tsx` instead of `HISTORY_DEFAULT_COL_DEF`. The Fills grid keeps its client-side
     filters (proposal, out of scope).
2. **Blotter (History).** Remove `onFilterChanged`, its prop on `AgGridReact`, and the
   `FilterChangedEvent` and `dateFilterToConditions` imports. `filters` now comes only from the
   Filter Builder and the saved state.
3. **dateFilter.ts is repurposed** for the Today filter. The AG Grid parts are deleted:
   `DateFilterModel`, `dateFilterToConditions`, `localDayComparator`, `DATE_FILTER_PARAMS`. It
   keeps the local-midnight rule (`startOf`) and adds:
   ```ts
   /** The Filter Builder's relative "Today" operator on a date field (SPEC-0132). */
   export const TODAY_OPERATION = '__today';
   /** The value a Today condition carries, so value-less conditions are not dropped as empty. */
   export const TODAY_VALUE = 'today';
   /** Today's local midnight and tomorrow's, as ISO-8601 instants. */
   export function todayBounds(now: Date = new Date()): { from: string; to: string };
   /**
    * Replaces each Today condition with field__gte <today's local midnight> and
    * field__lt <tomorrow's>, worked out from `now`. Other conditions pass through unchanged and keep
    * their order. Returns a new array.
    */
   export function resolveRelativeFilters(filters: FilterCondition[], now: Date = new Date()): FilterCondition[];
   ```
4. **Bounds are worked out at the two places filters leave the UI**, so a Today condition stays
   relative everywhere else (state, saved state, Filter Builder, filter count):
   - `OMSApiService#buildQueryParams` runs `resolveRelativeFilters(filters)` before building
     parameters. Today becomes `transactTime__gte=<instant>&transactTime__lt=<instant>`. History
     `loadData` (also run by auto-refresh) works the bounds out again on each request.
   - `RSocketStreamingService#convertToStreamFilter` runs `resolveRelativeFilters(uiFilters)` before
     mapping. Today becomes `GTE` and `LT` conditions. A Live blotter works the bounds out again on
     each (re)subscribe: filter change, reconnect or Include Snapshot toggle. Shown again with unchanged
     filters does not resubscribe (SPEC-0056), so it keeps its bounds (corrected at verify).
5. **FilterBuilder.**
   - Add `{ value: TODAY_OPERATION, label: 'Today', types: ['date'] }` to `allOperators`, so only
     date fields offer it.
   - When the operator changes to Today, the rule gets `value: TODAY_VALUE, value2: undefined`.
     When it changes from Today to another operator, the value is cleared.
   - The value input (and the second value) is not rendered for a Today rule.
   - `handleApply` keeps a Today rule (its value is non-empty) and skips the `datetime-local`
     conversion for it. The "N active" count includes it unchanged.
   - Reopening maps `operation: '__today'` back to the rule's operator, which the code already does.
6. **Saved state** needs no code change. `convertFiltersToState` saves `transactTime__today: 'today'`,
   and `convertFiltersFromState` splits `__today` back (the regex `__\w+`). AC-6 is covered by a test.

```mermaid
sequenceDiagram
  participant FB as FilterBuilder
  participant B as Blotter / StreamingBlotter
  participant S as BlotterStateService
  participant API as OMSApiService.buildQueryParams
  participant RS as RSocketStreamingService.convertToStreamFilter
  FB->>B: onApply([{field: transactTime, operation: __today, value: today}])
  B->>S: save {transactTime__today: today}
  B->>API: getOrders(filters) [History]
  API->>API: resolveRelativeFilters(now) → __gte / __lt local midnights
  B->>RS: convertToStreamFilter(filters) [Live]
  RS->>RS: resolveRelativeFilters(now) → GTE / LT local midnights
```

Where each What Changes bullet happens:
- No column filters: steps 1 and 2.
- Filter Builder as the only filter UI, applied on the backend: step 2 (nothing overwrites it) and
  step 4 (unchanged paths).
- Today operator: steps 3, 4 and 5.
- Saved as relative: step 6, with bounds worked out only at the step 4 boundaries.

## Contract Changes

None. The query API already accepts `field__gte` / `field__lt` instants, and the stream already
accepts `GTE` / `LT` conditions. No OpenAPI or Avro file changes, and `__today` never reaches a
backend.

## Data & Persistence

None for the server. The browser-saved blotter state (`BlotterStateService`, localStorage) can now
hold a `<field>__today: 'today'` entry, in the existing key format. Old saved states load unchanged:
their filters were already plain conditions.

## Events & Messaging

None. No order events, outbox or Kafka changes. The stream subscription payload keeps its shape
(`StreamFilter`) and carries ordinary `GTE`/`LT` conditions.

## Domain, State & Orchestration

None. UI-only change: no order state, state machine or task pipeline involvement. Validation: the
Filter Builder offers Today only for date fields, so an `__today` condition on a non-date field can
come only from an edited localStorage entry. `resolveRelativeFilters` resolves it the same way, and
the backend then validates the field as it does any filter.

## Alternatives & Decisions

- **Decision: work out Today in the UI, at the service boundary.** Rejected alternatives:
  - A `TODAY` operator in the query API and the stream contract. That is a contract change in two
    services for something both can already do with GTE/LT. It also needs the server to know the
    user's time zone, while the blotters show local time.
  - Resolving in the Filter Builder, at Apply, into fixed instants. That saves fixed dates, so a
    saved Today would mean a past day (fails AC-6).
- **Decision: Today means [local midnight, next local midnight), not "from local midnight
  onwards".** It is the same day meaning the old date column filter had (`dateFilterToConditions`
  `equals`), and the same in both modes. Rejected: an open upper bound. It would keep a Live
  blotter showing orders after midnight, but then a History reload would mean something different
  from Live.
- **Decision: switch filters off per column in ColumnConfigService, and in the default column
  definitions.** Rejected: only `defaultColDef.filter = false`. A column's own `filter` overrides the
  default, so the headers would still show filters.
- **Decision: the Fills grid keeps its filters,** through its own `FILLS_DEFAULT_COL_DEF`. It holds
  every fill of one order, so client-side filtering is complete there (proposal Open Questions).
- **Decision: drop `DateFilterModule` from `OMS_GRID_MODULES`.** No remaining grid has a date column
  filter (the Fills grid's Transact Time column uses the text filter). Keep `TextFilterModule` and
  `NumberFilterModule` for the Fills grid. The "every listed module is needed" test now also runs
  the Fills grid scenario, so those two stay proven necessary.
- No new dependency and no build change (P-17).
- **Changed during implementation: `DateFilterModule` stays registered.** The decision above to drop
  it was wrong. Without the module, the Fills grid scenario in `gridModules.test.tsx` fails with AG
  Grid error #200 (`agDateColumnFilterHandler`). AG Grid infers a date cell type from the Transact
  Time ISO strings, so that `filter: true` column gets the date filter. All three filter modules
  now serve only the Fills grid. Their comments in `gridModules.ts` say so, and the "every listed
  module is needed" test now runs the Fills grid too.

## Risks & Mitigations

- **A column still shows a filter** because a column definition sets its own `filter`. Mitigated:
  the AC-1 tests check every column definition of both entities (unit), and that no header filter
  button renders in a real grid (gridModules test).
- **A blotter left open over midnight keeps yesterday's Today.** Accepted in the proposal. History
  auto-refresh and every Live resubscribe work the bounds out again. Documented in admin-ui.md.
- **Today plus another filter on the same field** (for example Today and `transactTime__gte`). In
  the query parameters, keys collide, and the later one wins (the existing `buildQueryParams`
  behaviour for any duplicate key). The stream ANDs both. This is an edge case, and the existing
  behaviour for duplicate operators. Not changed.
- **Removing DateFilterModule breaks a grid** that still asks for a date filter. Mitigated: the
  gridModules tests run every grid configuration and fail on AG Grid error #200.
- **Daylight saving time**: day bounds come from `new Date(y, m, d + n)` (calendar arithmetic), so a
  DST day is 23 or 25 hours long. A test runs it under a DST zone.

## Test Strategy

Frontend tests run with Vitest (`cd oms-ui/frontend && npx vitest run <file>`); lint runs in verify.

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit | `services/ColumnConfigService.test.ts` › "no blotter column has a filter (SPEC-0132)" | For Order and Execution metamodels (date, number, text, enum, boolean, notices), every `getAllColumnConfig` column has `filter === false`, with no `filterParams` or `filterValueGetter`. Replaces the SPEC-0060 filter tests. |
| AC-1 | unit | `theme/gridOptions.test.ts` (new) › "blotter defaults enable no filter" | `HISTORY_DEFAULT_COL_DEF.filter` and `LIVE_DEFAULT_COL_DEF.filter` are false; `FILLS_DEFAULT_COL_DEF.filter` is true. |
| AC-1 | component (real grid) | `theme/gridModules.test.tsx` › history/live configuration tests (`runGrid`) | A real grid with the blotters' column definitions renders no `.ag-header-cell-filter-button` and no column filter (`api.getColumnFilterInstance` / `isColumnFilterPresent`). The sort still applies. |
| AC-1 | component | `components/Blotter.test.tsx` › "passes no onFilterChanged to the grid" | The mocked grid gets no `onFilterChanged` prop, so the grid cannot replace the Filter Builder's filters. Replaces "Blotter header filters". |
| AC-2 | component (real grid) | `theme/gridModules.test.tsx` › live configuration (`runGrid`, scenario live) | After rows arrive by transaction, every streamed row is displayed, and `api.isAnyFilterPresent()` is false, even after `setFilterModel` is attempted. |
| AC-3 | component | `components/Blotter.test.tsx` › "sends its filters to the execution search" (existing) and "sends Filter Builder filters to the order search (SPEC-0132)" | Applied conditions (symbol `__like`) reach `getOrders` / `getExecutions` unchanged. |
| AC-3 | component | `components/StreamingBlotter.test.tsx` › "subscribes with the Filter Builder's filters (SPEC-0132)" | The filters passed to `convertToStreamFilter` are the applied (saved) Filter Builder conditions. |
| AC-3 | unit | `services/RSocketStreamingService.test.ts` › existing convertToStreamFilter tests | LIKE/EQ/BETWEEN mapping unchanged. |
| AC-4 | component | `components/FilterBuilder.test.tsx` › "offers Today only for date fields" and "a Today rule has no value input and counts as active" | Operator options for transactTime include Today, but not for symbol or side. Choosing Today hides the value inputs, "1 active" shows, and Apply calls `onApply` with `{ field: 'transactTime', operation: '__today', value: 'today' }`. |
| AC-5 | unit | `services/dateFilter.test.ts` › "todayBounds is today's and tomorrow's local midnight", "resolveRelativeFilters replaces Today and keeps the rest", "a DST day spans 23 hours" | With a fixed `now`, the bounds equal `new Date(y, m-1, d).toISOString()` and the next day's. Other conditions are kept in order. Under `TZ=Europe/Zurich` on 2026-03-29 the bounds are 23 h apart. |
| AC-5 | unit | `services/OMSApiService.test.ts` › "getOrders sends a Today filter as the local day's bounds" | With faked time (`vi.setSystemTime`), the request params hold `transactTime__gte` / `transactTime__lt` = those instants, and no `transactTime__today`. |
| AC-5 | unit | `services/RSocketStreamingService.test.ts` › "convertToStreamFilter sends Today as GTE and LT" | With faked time, the StreamFilter holds `GTE` and `LT` conditions on transactTime with the same instants. |
| AC-6 | unit | `services/filterUtils.test.ts` › "a Today filter is saved as the operator, not instants" | `convertFiltersToState` gives `{ transactTime__today: 'today' }`, and `convertFiltersFromState` gives the Today condition back. |
| AC-6 | unit | `services/OMSApiService.test.ts` › "a restored Today filter means the day it is sent" | The same restored condition sent with the system time set to two different days gives each day's own bounds. |
| AC-7 | component | `components/FilterBuilder.test.tsx` › "reopens a Today filter as the Today operator" | With `currentFilters` holding the Today condition, the rule shows transactTime and the Today operator, with no value input. |
| AC-7 | component | `components/Blotter.test.tsx` › "counts a saved Today filter as one filter" | With saved state `{ transactTime__today: 'today' }`, the toolbar's Filters button shows a count of 1. |

The obsolete tests go: the AG Grid date filter tests in `dateFilter.test.tsx`
(`dateFilterToConditions`, `localDayComparator`, the grid-vs-server parity test, `DATE_FILTER_PARAMS`)
and the SPEC-0060 filter assertions in `ColumnConfigService.test.ts`. They tested behaviour that
this ticket removes. `dateFilter.test.tsx` is replaced by `dateFilter.test.ts` (it no longer
renders a grid).

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract changes; oms-ui only. |
| P-02 | Specification before code, generated models only | comply | Behaviour is specified in this ticket's ACs before code. No hand-written model duplicates a generated one; `FilterCondition` is an existing UI type. |
| P-03 | Never edit generated code | comply | No generated file is touched. |
| P-04 | Contracts evolve compatibly | n/a | No contract change; the backends get only GTE/LT conditions they already accept. |
| P-05 | Every state change is recorded in the event log | n/a | No order state change; UI filtering only. |
| P-06 | Kafka only through the transactional outbox | n/a | No Kafka publishing. |
| P-07 | Schema changes through new Liquibase changesets | n/a | No database change. |
| P-08 | Concurrency and idempotency are explicit | n/a | No server-side writes or consumers. Resubscribing with recomputed bounds is the existing subscription flow. |
| P-09 | Commands and queries stay separate | comply | Filters still go only to the query API and the stream; no command path is involved. |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No state transitions. |
| P-11 | Layering and conventions | comply | Follows the closest example (`dateFilter.ts` local-midnight rule). Resolution sits in the existing service boundary methods (`buildQueryParams`, `convertToStreamFilter`). |
| P-12 | Jackson 3 only | n/a | No Java code. |
| P-13 | Errors and validation follow the framework specs | n/a | No API error paths change; a malformed saved filter still reaches the backend's existing validation. |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC has a named Vitest test above, written before the implementation; production changes come with test changes in oms-ui. |
| P-15 | Observability | n/a | UI-only change with no new flow; no backend logging or metrics affected. |
| P-16 | Security | comply | No secrets. Filters still go through the authenticated query API and stream; entitlement filtering (SPEC-0097) is unaffected. |
| P-17 | Simplicity and dependencies | comply | No new dependency; removes code (header filter conversion, AG Grid date filter params). |
| P-18 | Modules build standalone | comply | oms-ui's own build and tests (`npm test`, lint, build) pass; no other module changes. |
| P-19 | Documentation follows behaviour | comply | `oms-knowledge-base/ui/admin-ui.md` updated in this ticket (see below). |

## Knowledge Base Updates

- `oms-knowledge-base/ui/admin-ui.md`:
  - Dynamic Filtering: replace the column filter and date column filter text (SPEC-0060) with this
    ticket's text. Blotter columns have no column filters, and Filters (Filter Builder) is the only
    filter, applied by the query API (History) or the stream (Live).
  - Filter Builder: add the Today operator. It covers date fields, is saved as relative, and is
    worked out into local-midnight bounds on every request or subscribe, with no midnight rollover
    while a blotter stays open.
  - Blotter component: remove the `onFilterChanged` bullet.
  - Order detail Fills grid: note that it keeps client-side column filters.
- `oms-knowledge-base/ui/design-system.md` (added during implementation; the KB checker flagged it as
  drifted from `gridModules.test.tsx`): Modules says that column filters exist only in the Fills grid,
  and that the module test checks blotter headers for filter buttons.
