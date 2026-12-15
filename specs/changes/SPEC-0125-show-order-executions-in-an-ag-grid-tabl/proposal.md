# Proposal — SPEC-0125: Show order executions in an ag-grid table

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The goal (ticket.md): the order detail screen in oms-ui should show the order's executions in an
ag-grid table, and clicking an execution should open it in the execution detail screen.

**How it works today.** The order detail is `DetailModal.tsx`, opened by double-clicking or pressing
Enter on an order in a blotter. It has two tabs:
- **Details**: the field panel;
- **History**: the event and command timeline (SPEC-0074).

**The problem.** The order detail does not list the order's fills. To see them, a trader or
operator has to:
1. switch to the Executions blotter;
2. filter it by the order id, or by the root order id for a client order;
3. open each fill from there.

This is slow. It is also error-prone for a client order, which has no executions of its own: its
fills are recorded on its market orders, linked by `rootOrderId` (SPEC-0022).

**Why now.** Since SPEC-0124, the exchange simulator fills orders in several executions, so most
orders now have more than one fill to inspect.

**Related knowledge-base pages:**
- `oms-knowledge-base/ui/admin-ui.md` §8 (the order detail modal);
- `oms-knowledge-base/capabilities/admin-ui.md`.

## What Changes

- **Executions tab.** The order detail gains a third tab, **Executions**. It shows an ag-grid table
  of the order's executions, read from the existing query API (`GET /api/query/executions/search`).
  - **Root orders** (a client order, or a market order with no parent) list every execution in
    their order tree, matched by `rootOrderId`.
  - **Child orders** (a market order under a client order) list their own executions, matched by
    `orderId`.
- **Columns.** The grid shows, oldest fill first:
  - execId, order id, execType;
  - lastQty and lastPx;
  - cumQty, leavesQty and avgPx;
  - lastMkt and transactTime.

  Numbers are formatted as in the blotters.
- **Opening an execution.** Clicking an execution row, or pressing Enter on a focused row, opens
  that execution in the execution detail screen: the same `DetailModal` with
  `domainObject="Execution"` that the Executions blotter opens. It appears over the order detail.
  Closing it, with Close or Escape, returns to the order detail with the Executions tab still
  shown.
- **Loading and errors.** The executions are fetched when the tab is first selected, not when the
  modal opens, as the History tab does.
  - An order with no executions shows "No executions for this order".
  - A failed request shows the error with **Retry**, and the other tabs keep working.
- **Escape closes only the top dialog.** Today every open dialog closes on Escape; with stacked
  dialogs, only the topmost one should.
- **No contract, backend or message change.**

## Scope

### In scope

- The Executions tab, its ag-grid table and the stacked execution detail, in `oms-ui/frontend`.
- The Escape behaviour for stacked dialogs (`useDialog`).
- Unit tests in Vitest and React Testing Library.
- The `ui/admin-ui.md` and `capabilities/admin-ui.md` updates.

### Out of scope

- Live updates of the executions while the modal is open. The tab shows what the query API
  returned when it was loaded; **Retry/Refresh** reloads it.
- Executions in the streaming (Live) blotter's own data. The tab always reads the query API, in
  both Live and History modes.
- Editing, busting or correcting executions from the grid.
- Column choice, filtering or saved layout for this grid. It has a fixed column set.
- Paging past the first 500 executions of one order. A note says when more exist.
- Any oms-core or contract change.

## Acceptance Criteria

- **AC-1** — Given the detail modal of an order, when it opens, then it shows the tabs
  **Details**, **History** and **Executions**, and no executions request is sent until the
  Executions tab is selected. The detail modal of an execution shows no tabs.
- **AC-2** — Given a market order `O1` that is a child of `C1` (rootOrderId `C1`), when its
  Executions tab is selected, then oms-ui requests `/api/query/executions/search` with
  `orderId=O1`. Given a root order `C1` (rootOrderId `C1`, or none), it requests
  `rootOrderId=C1`. In both cases the sort is `transactTime,ASC` and the page size is 500.
- **AC-3** — Given the request returns three executions, when the tab shows, then an ag-grid
  renders three rows, oldest first, with the columns listed above and the values formatted as in
  the blotters (e.g. lastQty `1,000`, lastPx `170.01`).
- **AC-4** — Given the grid shows executions, when the user clicks an execution row, or focuses a
  row and presses Enter, then an execution detail dialog ("Execution details") opens over the order
  detail, showing that execution's fields. The order detail stays open.
- **AC-5** — Given an execution detail is open over the order detail, when the user presses Escape
  once, then only the execution detail closes, and the order detail stays open on the Executions
  tab. A second Escape closes the order detail.
- **AC-6** — Given the request returns no executions, when the Executions tab is selected, then the tab shows "No executions for this
  order" and no grid rows.
- **AC-7** — Given the request fails (e.g. a network error or 500), when the Executions tab is selected, then the tab shows the error
  message and a **Retry** button. Retry sends the request again and shows the rows on success.
  Switching to Details still works meanwhile.
- **AC-8** — Given the response reports more executions than the 500 shown (totalElements 750),
  when the Executions tab is selected, then the tab shows "Showing the first 500 of 750 executions".
- **AC-9** — Given the existing order and execution detail tests, the blotter tests and the
  dialog keyboard tests, when the oms-ui test suite runs, then they all pass. The Details and
  History tabs behave as before.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-ui (plus oms-knowledge-base pages) |
| Contracts (OpenAPI / Avro) | none: uses the existing `GET /api/query/executions/search` with the `orderId` and `rootOrderId` filters |
| Data (tables, migrations) | none |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | oms-ui only: `DetailModal`, a new `OrderExecutions` component, `useDialog`, `OMSApiService` (an executions-for-order call) |
| Knowledge base | `ui/admin-ui.md` (§8, the detail modal tabs and keyboard table), `capabilities/admin-ui.md` (behaviour and verification list) |

## Open Questions

- [resolved] Should the executions be a tab or a section under Details? → assumption: a third tab,
  **Executions**, loaded on first selection like History. This keeps the Details tab fast and
  unchanged, and the grid gets the full height. It is cheap to change.
- [resolved] Which executions belong to a client order? → assumption: a root order shows every
  fill in its tree (`rootOrderId`), and a child order shows its own (`orderId`). A client order has
  no executions of its own (`ValidateExecutionTask`: fills happen on its market orders), so this
  is the only useful view, and the order id column shows which market order each fill belongs to.
- [resolved] Does a single click or a double click open an execution? → assumption: a single
  click, as the goal says ("clicking on an execution"), and Enter for the keyboard. In the
  blotters a double click opens the detail, but this grid has no other use for a single click.
- [resolved] Should busted executions be shown? → assumption: yes, as the query API returns them;
  the execType column shows what each one is.
