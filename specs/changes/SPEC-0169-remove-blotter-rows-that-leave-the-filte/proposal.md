# Proposal — SPEC-0169: Remove blotter rows that leave the filter

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

A live blotter keeps showing rows that no longer match its filter.

- **What a trader sees.** With the filter state = LIVE, an order that fills stays in the blotter as
  LIVE. The row is wrong until the next subscription: a filter change, a reconnect or a page reload.
- **Cause.** `KafkaEventStreamProvider` applies the filter to each live event and drops the ones that
  do not match. The client is never told, so it keeps the last state it was sent.
- **It is not only the state.** It happens for any filtered field that changes, for an execution
  filtered on status APPLIED that is busted, and for a change that arrives while the snapshot is read.
- **The count is wrong too.** M in "Showing N of M" grows only when an order is created. An order that
  enters the filter by a state change adds to N but not to M, so the bar can read "Showing 2 of 1".

A trader who filters on working orders acts on that list. If nothing is done, the list contains
orders that are filled, cancelled or rejected, and it gets more wrong the longer it stays open.

Related pages: [FR-025](../../../oms-knowledge-base/capabilities/functional-requirements/FR-025-filter-streams.md),
[Real-time Streaming](../../../oms-knowledge-base/capabilities/real-time-streaming.md).

## What Changes

- **The stream tells the client when a row leaves the filter.** When a row this subscription was sent
  changes so that it no longer matches, the stream sends an event of a new type. It carries the row's
  key (order id; for a fill also the execution id) and the version of the change, and no other field.
- **Only for rows that were sent.** A change to an order this subscription was never sent produces
  nothing, whether it did not match, lay beyond the snapshot limit or belongs to another account.
- **The blotter removes the row.** A paused or hidden blotter takes the removal in like any other
  update and shows it when it is resumed or shown again.
- **An order that matches again comes back**, with its newer version. An older version, redelivered
  after the removal, does not bring it back.
- **"Showing N of M" counts rows that enter and leave**, not only rows that are created.
- A subscription without a filter behaves as today: every row always matches.

## Scope

### In scope

- `orders.stream` and `executions.stream`, with and without a snapshot.
- The live blotters for orders and executions, and their count.
- FR-025, Real-time Streaming, Streaming Service and the service's README state the rule.

### Out of scope

- **What a filter means** (numbers compared as text, unknown fields and so on): SPEC-0170.
- **Rows that leave because time passes.** A Today filter keeps the day it was sent with, as the UI
  page documents.
- **History.** It reads a page from the database, which is right at the moment it is read.
- **Rows that change without an event**, such as tables cleaned by hand.
- **The order detail dialog.** It filters on ids, which do not change. It ignores the new event.

## Acceptance Criteria

- **AC-1** — Given a subscription to orders with the filter state = LIVE that was sent order A at
  version 3, when the message with A at version 4 in state FILLED arrives, then the stream sends
  exactly one leave event with A's order id and version 4, without any other field of the order.
- **AC-2** — Given a subscription to executions with the filter status = APPLIED that was sent a fill,
  when the fill is busted, then the stream sends exactly one leave event with its order id, execution
  id and version.
- **AC-3** — Given a filtered subscription, when a non-matching change arrives for an order it was
  never sent (one that never matched, one beyond the snapshot limit, and one of an account the
  subscriber is not entitled to), then the stream sends nothing for any of the three.
- **AC-4** — Given an order that is in the snapshot, when a change that takes it out of the filter
  arrives while the snapshot is still being read, then the stream sends its leave event after
  `SNAPSHOT_END`.
- **AC-5** — Given an order that left the filter at version 4, when version 3 is delivered again and
  then version 5, which matches, arrives, then the blotter does not show the order for version 3 and
  shows it once, with the values of version 5.
- **AC-6** — Given a blotter that shows an order, when the leave event arrives, then the grid no longer
  holds the row after the next update; when the blotter is paused or hidden at that moment, then the
  row is gone as soon as it is resumed or shown.
- **AC-7** — Given a blotter whose snapshot held every matching order and that reads "Showing 1 of 1",
  when another order enters the filter by a state change and then the first one leaves, then the bar
  reads "Showing 2 of 2" and then "Showing 1 of 1".
- **AC-8** — Given a snapshot that was cut at its limit, when orders enter and leave, then M is never
  smaller than N.
- **AC-9** — Given a subscription without a filter, when orders and fills change, then it receives the
  same events as before this ticket and no leave event; and an open order detail that receives a leave
  event keeps its data.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-streaming-service, oms-ui, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | None. The RSocket events are not in oms-contracts; they get one new event type (additive) |
| Data (tables, migrations) | None |
| Events / Kafka topics | None. The topics are read as before |
| Consumers (oms-ui, downstream) | oms-ui handles the new event type. An older UI logs an error for it and otherwise behaves as today. The service keeps the keys and versions of the rows it sent for each filtered subscription, in memory, as it already does for snapshot rows |
| Knowledge base | FR-025, `capabilities/real-time-streaming.md`, `architecture/context/streaming-service.md`, `ui/admin-ui.md`; README of oms-streaming-service |

## Open Questions

- [resolved] What does a paused blotter show when a row leaves? → assumption: nothing until it is
  resumed. Pause means the grid stands still; the removal counts as a pending update.
- [resolved] How exact is M when the snapshot was cut at its limit? → assumption: exact while the
  snapshot held every matching row. Beyond the limit nobody knows whether an order that appears was
  already counted, so M is kept at N or above and corrected by the next snapshot.
- [resolved] Should the leave event say why the row left, or its new state? → no. The key and the
  version are enough to remove it, and nothing that no longer matches is sent.
