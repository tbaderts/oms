# Proposal — SPEC-0131: Tidy order detail tabs and execution display

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The order detail modal (SPEC-0125) is where a trader checks how an order is doing, and fills are
what matter most after the order's fields. Today:

- Its tabs read Details, History, Executions, so the fills sit behind the event history.
- The Executions tab lists fills oldest first (`OrderExecutions.tsx` sorts by transact time
  ascending, and `OMSApiService.getOrderExecutions` asks the query API for `transactTime,ASC`, page
  size 500). On a working order the latest fill is at the bottom, and past 500 fills it is not
  loaded at all.
- The Executions tab has no Symbol column (`ORDER_EXECUTION_COLUMNS`). A client order's tab shows
  the fills of all its market orders, so the instrument is not obvious from the row.
- The executions blotter (REST and live) is the other place a user reads fills. oms-core's
  metamodel already lists `symbol` among the execution blotter's default columns
  (`MetamodelService.EXECUTION_DEFAULT_COLUMNS`, SPEC-0069), and every stored execution has one;
  nothing pins in oms-ui that the column is shown and filled in both modes.

The requester asked for these three fixes (ticket Goal). Doing nothing leaves the fills harder to
reach and read than the history.

## What Changes

- The order detail modal's tabs are in the order **Details, Executions, History**. Details stays
  the tab shown first.
- The Executions tab lists fills **newest first** by transact time: on load, and when a fill
  arrives live. It loads the newest fills from the query API (`transactTime,DESC`), so with more
  than the page size the newest are the ones shown. The tab's caption says so.
- The Executions tab has a **Symbol** column, right after Order ID.
- The executions blotter shows a **Symbol** column, filled from the execution, in both REST and
  streaming mode, with the default layout. (This already holds through oms-core's metamodel; the
  change pins it with tests.)

No API, schema or message changes.

## Scope

### In scope

- `DetailModal.tsx`: tab order.
- `OrderExecutions.tsx` and `OMSApiService.getOrderExecutions`: newest-first order and the Symbol
  column.
- Tests for the executions blotter's Symbol column in both modes.
- The knowledge base page for the order detail modal and the Executions tab.

### Out of scope

- A user's saved blotter layout: if a user saved a column set without Symbol, it stays as saved.
  The column selector adds it back. Layouts are the user's choice and are not migrated.
- The History tab's order (it stays oldest first, a timeline).
- Sorting of the executions blotter itself (its default sort is already `transactTime,DESC`).
- The execution detail modal's own fields.

## Acceptance Criteria

- **AC-1** — Given an order's detail modal, when it opens, then its tabs are, in order, Details,
  Executions, History, and Details is the selected tab.
- **AC-2** — Given an order whose executions load with transact times t1 < t2 < t3, when the
  Executions tab is shown, then the rows are in the order t3, t2, t1, and the query API is asked
  for `sort=transactTime,DESC`.
- **AC-3** — Given the Executions tab is shown with fills loaded, when a new fill with a later
  transact time arrives on the live stream, then it is the first row; and a fill whose transact
  time falls between two loaded ones is placed between them.
- **AC-4** — Given the Executions tab with a loaded fill whose symbol is `AAPL`, when it is shown,
  then there is a Symbol column, right after Order ID, and that row's cell reads `AAPL`.
- **AC-5** — Given the executions blotter with the default layout from the metamodel, in REST mode
  and in streaming mode, when an execution with symbol `AAPL` is shown, then the grid has a Symbol
  column and that row's cell reads `AAPL`.
- **AC-6** — Given the change, when oms-ui's verify commands run (tests, lint, Gradle check), then
  they pass.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-ui |
| Contracts (OpenAPI / Avro) | none: `symbol` and `transactTime` sorting already exist on the query API's executions search |
| Data (tables, migrations) | none |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | oms-ui only; no API consumer changes |
| Knowledge base | `ui/admin-ui.md` (order detail tabs, Executions tab: order, columns, query sort) |

## Open Questions

- [resolved] Should a user's saved executions-blotter layout without Symbol be changed to show it?
  → assumption: no, saved layouts are the user's choice; the default layout shows it and the column
  selector adds it. Cheap to revisit.
- [resolved] Should the History tab also become newest first? → assumption: no, the goal names the
  Executions tab only; the history reads as a timeline.
- [resolved] Where does the Symbol column go in the Executions tab? → assumption: right after
  Order ID, as in the executions blotter's default columns.
