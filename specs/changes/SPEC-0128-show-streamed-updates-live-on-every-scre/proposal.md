# Proposal — SPEC-0128: Show streamed updates live on every screen

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The goal (ticket.md) asks that whatever the streaming service sends about an order or an execution
shows on screen at once, wherever that object is displayed. Only the event log (the History tab) is
excluded, because it is not streamed.

Today only the streaming blotters' grids are live:
- **The order and execution detail dialogs are frozen.** `StreamingBlotter` and `Blotter` open
  `DetailModal` with the row's data as it was at the double-click (`selectedItem`). Later fills,
  state changes or a bust do not reach the open dialog, even though the grid row behind it updates.
- **The order's Executions tab (SPEC-0125) is fetched once** over REST. A fill that arrives while it
  is open shows only after the user presses Refresh, a gap that review noted in SPEC-0125.
- **An execution's detail opened from that tab** is a copy of the tab's row and never changes.

Traders watch working orders fill in these dialogs, so a stale dialog misleads them. It shows less
filled and a different state than the blotter row next to it, and they have to close and reopen it,
or press Refresh, to trust it. Doing nothing keeps that inconsistency on the screens used most for a
single order.

Related pages: `oms-knowledge-base/ui/admin-ui.md` (detail dialog, Executions tab, streaming
blotters) and `architecture/context/streaming-service.md`.

## What Changes

- An open **order detail** shows the order's streamed updates as they arrive, whichever blotter or
  data mode it was opened from. The dialog stays open on the tab the user chose.
- The order detail's **Executions tab** adds a streamed fill of the order as a new row. For a root
  order this includes its child orders' fills. A streamed correction or bust updates the existing
  row. Refresh stays available.
- An open **execution detail**, opened from the executions blotter or from an order's Executions tab,
  shows that execution's streamed updates.
- The **History tab** is unchanged: it is fetched when shown, as today.
- **oms-streaming-service** (additive): execution events carry `rootOrderId`, already present on
  the Avro `Execution` record, and execution subscriptions can filter on it. Existing subscribers
  see one more field; nothing is removed or renamed.

## Scope

### In scope

- Live updates in the order detail (all tabs except History) and the execution detail, in both data
  modes.
- Live new, corrected and busted executions in the Executions tab.
- `rootOrderId` on the streamed execution DTO and as an execution filter field.
- Behaviour when the stream is unavailable, drops or reconnects while a dialog is open.
- Knowledge base: `ui/admin-ui.md` and `architecture/context/streaming-service.md`.

### Out of scope

- The History tab and the event log: not streamed (goal).
- The REST-mode blotter grids: REST mode is the user's choice of a non-streaming grid (see Open
  Questions).
- The Outbox and Dead letters views: their data is not streamed.
- Order entry: it has no streamed object on screen.
- Quotes and quote requests: no entities or streams exist.
- Changes to how the streaming blotters pause or hold hidden views (SPEC-0056, SPEC-0057).

## Acceptance Criteria

- **AC-1** — Given an order's detail is open on any tab, opened from the streaming or the REST orders
  blotter, when the stream delivers an update of that order (e.g. cumQty 0 → 100, state LIVE →
  FILLED), then the Details tab shows the new values without any user action, the dialog stays open
  and the selected tab is unchanged.
- **AC-2** — Given an order's detail is open, when the stream delivers updates of other orders only,
  then the dialog's values do not change.
- **AC-3** — Given a root order's Executions tab is shown, when the stream delivers a new fill of that
  order or of one of its child orders, then the fill appears as a row without pressing Refresh, and
  the row count shown grows by one. A fill of an unrelated order does not appear.
- **AC-4** — Given an execution is a row in the Executions tab, when the stream delivers a correction
  or a bust of it, then that row shows the new values and status, and no duplicate row appears.
  The same applies to an execution that was already loaded when the stream repeats it.
- **AC-5** — Given an execution's detail is open, from the executions blotter or from an order's
  Executions tab, when the stream delivers an update of that execution, then the detail shows the
  new values without user action.
- **AC-6** — Given a detail dialog is open, when the streaming service is unavailable or the connection
  drops, then the dialog keeps showing its last data with no error replacing it, and once the
  connection is back it shows the object's current state, including changes made while disconnected.
- **AC-7** — Given a detail dialog that listens to the stream, when it is closed, then its
  subscriptions are cancelled (the streaming service records the unsubscribe).
- **AC-8** — Given oms-streaming-service, when a fill whose Avro record has `rootOrderId` R is
  streamed, then the execution event carries `rootOrderId` R, and a subscription filtered on
  `rootOrderId` EQ R receives it while one filtered on another root does not.
- **AC-9** — Given the change, when the oms-ui and oms-streaming-service verify commands run, then all
  existing tests pass, including the History tab's, which still loads only when shown.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-ui, oms-streaming-service (also oms-knowledge-base for the docs) |
| Contracts (OpenAPI / Avro) | none: `rootOrderId` is already on the Avro `Execution`; the streaming DTO gains it additively |
| Data (tables, migrations) | none |
| Events / Kafka topics | none: same topics, same consumers |
| Consumers (oms-ui, downstream) | oms-ui subscribes per open dialog; other RSocket subscribers see one extra execution field |
| Knowledge base | `ui/admin-ui.md` (detail dialog, Executions tab), `architecture/context/streaming-service.md` (execution fields and filters) |

## Open Questions

- [resolved] Should the REST-mode blotter grids become live too? → assumption: no. REST mode is the
  non-streaming grid the user picks, so its grid stays as it is. Its detail dialogs do go live
  (AC-1), because the goal names every screen and a dialog is about one object. This is cheap to
  extend later.
- [resolved] How does a root order's Executions tab learn about child orders' fills? → assumption:
  through a stream filtered on `rootOrderId`, which needs the additive streaming-service field
  (AC-8). The alternative, refetching over REST on each order update, would miss corrections that
  leave the order's quantities unchanged.
- [resolved] What does "immediately" mean? → assumption: with no user action, on the next render
  after the event arrives. No numeric latency target beyond the stream's own (the blotters already
  apply events per frame, SPEC-0057).
- [resolved] Should an update that arrives while the dialog's view is hidden (another tab) show? →
  assumption: yes, the dialog shows the current state when its view is shown again. The blotter grids
  keep their own hold behaviour.
