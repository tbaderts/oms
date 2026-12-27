# Proposal — SPEC-0132: Replace ag-grid column filters with stream filters

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

Ticket goal: disable the AG Grid column filters in oms-ui, because the Community edition filters only
on the client. Keep the Filters button (Filter Builder) as the one way to filter, applied to the data
the backend sends. Add a way to filter for today without entering a range.

How it behaves today:
- Both blotters set `filter: true` for every column (`theme/gridOptions.ts`, `HISTORY_DEFAULT_COL_DEF`
  and `LIVE_DEFAULT_COL_DEF`). Date columns get `DATE_FILTER_PARAMS` (`services/dateFilter.ts`).
- **Live blotter** (`StreamingBlotter`): a header filter filters only the rows the grid holds. The
  subscription (`convertToStreamFilter`) never sees it, and neither does the bounded snapshot
  (`snapshotLimit`). So a header filter hides rows without asking the server for the matching
  ones. With the snapshot capped, a header filter can show nothing even though the server has
  matching orders. The Filters button, in contrast, goes into the subscription.
- **History blotter** (`Blotter`): `onFilterChanged` turns the grid's filter model into server
  filters and *replaces* the Filter Builder's filters. So the two filter UIs overwrite each other,
  and the header filter does not show what the Filter Builder applied.
- **Today:** the Filter Builder has no relative date option. To see today's orders, a trader types
  a Between range with two `datetime-local` values, and has to edit them again every day. A saved
  range stays fixed to the day it was entered.

Who it affects: traders and operations users of both blotters. If we do nothing, the blotters keep
two filter UIs that disagree, and live results stay incomplete.

Related: `oms-knowledge-base/ui/admin-ui.md` (Dynamic Filtering, Filter Builder, Live blotter),
SPEC-0060 (column filter modules) and SPEC-0056 (filter state shared between modes).

## What Changes

- The History and Live blotter columns have no AG Grid column filter: no filter icon, no column menu
  filter, and the grid filters no rows on the client. Sorting and resizing are unchanged.
- The Filters button (Filter Builder) is the only filter UI. Its filters still go to the query API
  (History) and the stream subscription (Live), as they do today.
- The Filter Builder offers a **Today** operator for date fields. It needs no value input. It means
  "from local midnight today up to, not including, local midnight tomorrow", in the browser's time
  zone (the zone the blotters show times in). The backend gets the two instants as
  `__gte`/`__lt` (History) and `GTE`/`LT` (Live), operators both backends already support.
- A Today filter is saved as relative. When a saved Today filter is restored on a later day, it
  means that later day, not the day it was created.
- No **BREAKING** changes: no contract, API or stream message changes.

## Scope

### In scope

- oms-ui: remove the column filters from the History and Live blotters, and the code that only
  served them (the History blotter's `onFilterChanged`, the date filter params). Add the Today
  operator to the Filter Builder: resolving it, saving it, restoring it and counting it. Update
  tests.
- oms-knowledge-base: update `ui/admin-ui.md` (Dynamic Filtering, Filter Builder, date filters).

### Out of scope

- The order detail Fills grid (`OrderExecutions`, SPEC-0125). It loads every fill of one order, so
  client-side filtering there is complete and correct (see Open Questions).
- Other relative dates (yesterday, this week, last N hours). This ticket adds Today only.
- Moving a live Today filter to the new day automatically at midnight while the blotter stays open.
  The bounds are worked out again whenever the blotter subscribes or loads (see Open Questions).
- Any oms-streaming-service or oms-core change. Both already filter instants with GTE/LT.
- OR logic, or more operators, in the Filter Builder.

## Acceptance Criteria

- **AC-1** — Given the History blotter and the Live blotter with orders and executions columns (date, number, text, enum and boolean), when the grids render, then no column definition enables a filter (`filter` is falsy) and no header shows a filter button or a filter menu.
- **AC-2** — Given the Live blotter holding streamed rows, when the grid is shown, then every row the stream delivered is displayed: no client-side filter model exists that could hide one (`api.isAnyFilterPresent()` is false).
- **AC-3** — Given filters applied with the Filter Builder (for example symbol Contains "AAP"), when they are applied, then the History blotter's query API request carries them and the Live blotter's stream subscription carries them as conditions, as before this change.
- **AC-4** — Given the Filter Builder with a date field selected (for example transactTime), when the operator list is shown, then it contains **Today**; with Today chosen, no value input is shown and the rule counts as active. Given a non-date field (for example symbol or side), then the operator list does not contain Today.
- **AC-5** — Given a Today filter on transactTime applied at a fixed local clock time, when the History blotter loads, then the query API request carries `transactTime__gte` = today's local midnight and `transactTime__lt` = tomorrow's local midnight (ISO-8601 instants). When the Live blotter subscribes, the subscription carries `GTE` and `LT` conditions on transactTime with the same two instants. On a day when daylight saving time changes, the bounds are still the two local midnights (a 23 or 25 hour range).
- **AC-6** — Given a Today filter saved in the blotter state on one day, when the blotter is restored on a later day, then the request or subscription carries that later day's bounds. The saved state holds the Today operator, not fixed instants.
- **AC-7** — Given an active Today filter, when the Filter Builder is reopened, then the rule shows the field and the Today operator, and the toolbar's filter count includes it as one filter.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-ui, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | oms-ui users: header filters are gone and Filters is the one filter UI. oms-streaming-service and oms-core get only the GTE/LT conditions they already accept. |
| Knowledge base | `oms-knowledge-base/ui/admin-ui.md` (Dynamic Filtering, Filter Builder, Live blotter filtering) |

## Open Questions

- [resolved] Does the order detail Fills grid (`OrderExecutions`) also lose its column filters? → assumption: no. It holds every fill of one order, so client-side filtering there is complete, and the goal's reason (client-side filtering only) does not apply. Easy to reverse if wanted.
- [resolved] Does Today mean the trading day, the UTC day or the local day? → assumption: the browser's local calendar day. That is the zone the blotters show times in, and the one the former date column filter used (`dateFilter.ts`).
- [resolved] Should a Live blotter left open over midnight move its Today filter to the new day by itself? → assumption: no. The bounds are worked out again on every (re)subscription or reload, for example after reopening Filters, reconnecting or switching modes. The user's next action after midnight picks up the new day.
- [resolved] What about filters saved from the old column filters? → They are already stored as ordinary filter conditions (SPEC-0056), so they reappear as Filter Builder rules. Nothing needs migrating.
- [resolved] Does oms-streaming-service need a change? → No. `FilterService` already compares instants with GTE/LT (`Instant.parse`), so the module is dropped from the ticket.
