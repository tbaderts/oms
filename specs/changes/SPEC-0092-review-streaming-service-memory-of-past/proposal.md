# Proposal — SPEC-0092: Review streaming-service memory of past orders

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The requester cleaned the OMS tables and the blotter still showed orders that no longer exist. The
streaming service has a memory after all, although SPEC-0071 says it "holds no orders or executions"
(`oms-knowledge-base/architecture/context/streaming-service.md`).

**Where the memory is.** `KafkaEventStreamProvider` broadcasts live events through two hot sinks
created with `Sinks.many().replay().limit(100)`. Every new subscription on `orders.stream` or
`executions.stream` is first sent the last 100 order events and the last 100 execution events the
service has consumed since it started, however old they are:

- With a snapshot (the blotter's default), the per-subscription deduplication drops a replayed
  event only when the snapshot showed that order or fill. An order deleted from the database is not
  in the snapshot, so its replayed events pass and the blotter adds the row back. The same happens
  for an order that matches the filter but falls outside the snapshot limit.
- Without a snapshot, the subscriber still gets up to 100 old events presented as live.
- The orders receiver starts a new consumer group at `earliest` (the executions receiver already
  uses `latest`, SPEC-0071). A fresh group re-reads the whole `oms_orders` topic, which refills the
  replay buffer with orders from before any cleanup.

**Why it is there.** The code comment says the replay covers "events published while its snapshot
was being read". The live stream is attached after the snapshot (`snapshot.concatWith(live)`), so
an event published in between would otherwise be missed. The replay is a fixed-size stand-in for
attaching the live stream first: it covers that gap only when fewer than 100 events arrive during
the snapshot read, and it re-sends stale events to everyone.

**Do we need it?** Not in this form. The gap it covers is real and must stay covered, but it can be
covered per subscription without the service keeping past events. If nothing changes, the blotter
keeps showing deleted or out-of-snapshot orders after every reconnect, the knowledge base keeps
claiming the service holds nothing, and a burst of more than 100 events during a snapshot still
loses updates.

## What Changes

- A new subscription receives no event that was consumed before it subscribed. The service keeps no
  past events between subscriptions.
- With a snapshot: events published while the snapshot is being read are still delivered after
  `SNAPSHOT_END`, whatever their number, subject to the existing per-subscriber bound
  (`streaming.subscriber.max-pending`) and the existing version deduplication.
- An order or fill that is not in the database is not sent to a new subscriber unless a live event
  for it arrives after the subscription started.
- The orders receiver starts a new consumer group at `latest`, as the executions receiver does;
  later starts resume from the committed offset as today.
- The unused `streaming.buffer.replay-size` / `REPLAY_BUFFER_SIZE` setting is removed.
- No contract change, no change to the RSocket routes or payloads. Not breaking for oms-ui.

## Scope

### In scope

- `oms-streaming-service`: how live events reach subscribers (`KafkaEventStreamProvider`), the
  orders receiver's initial offset (`KafkaConfig`), configuration clean-up, tests.
- The streaming-service knowledge-base page and the real-time streaming capability page, so they
  describe the gap handling and say truthfully what is (not) held.

### Out of scope

- A way to tell connected blotters that tables were cleaned (a "reset" event). A blotter that is
  open during a cleanup keeps its rows until it reloads; reloading then shows the database.
- oms-ui changes. Its local storage holds layout preferences only, not rows.
- Kafka topic retention or purging topics as part of cleaning the tables.
- Deduplicating a Kafka redelivery between snapshots (unchanged; the client upserts by key).

## Acceptance Criteria

- **AC-1** — Given the service has consumed order events for an order that the query API no longer
  returns, when a client subscribes to `orders.stream` with a snapshot, then it receives only the
  snapshot rows, `SNAPSHOT_END` and events published after it subscribed, and no event for that
  order.
- **AC-2** — Given the service has consumed execution events for a fill that the query API no
  longer returns, when a client subscribes to `executions.stream` with a snapshot, then it receives
  no event for that fill.
- **AC-3** — Given the service has consumed order and execution events, when a client subscribes
  to either route without a snapshot, then it receives none of those earlier events, and it does
  receive an event consumed after it subscribed.
- **AC-4** — Given a client subscribes to `orders.stream` with a snapshot and 150 order events
  newer than the snapshot's versions are consumed while the snapshot is being read, when the
  snapshot completes, then all 150 events are delivered after `SNAPSHOT_END`, in consumption order.
- **AC-5** — Given the same setup as AC-4 for `executions.stream`, when the snapshot completes,
  then every fill consumed during the snapshot read and not shown in it is delivered after
  `SNAPSHOT_END`.
- **AC-6** — Given an event consumed during the snapshot read whose version is at or below the
  version the snapshot showed for that order or fill, when the snapshot completes, then that event
  is not delivered (existing deduplication still holds).
- **AC-7** — Given a subscriber that requests nothing while more than `max-pending` live events
  arrive during or after its snapshot, when the bound is passed, then its stream ends with an error
  and `oms.streaming.subscriber.overflow` is incremented for its route, as today.
- **AC-8** — Given the orders receiver's consumer options, when they are built, then
  `auto.offset.reset` is `latest`.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-streaming-service |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none on topics; the streaming consumer group starts at `latest` for `oms_orders` when it has no committed offset |
| Consumers (oms-ui, downstream) | oms-ui: no code change; a reconnect no longer resurrects deleted or out-of-snapshot rows |
| Knowledge base | `architecture/context/streaming-service.md`, `capabilities/real-time-streaming.md` |

## Open Questions

- [resolved] Should the memory be kept for any reason? → No: its only purpose is covering events
  published during the snapshot read, which a per-subscription attach-live-first approach covers
  without a cap and without stale events. Assumption, reversible; the proposal review is where to
  object.
- [resolved] Ticket type: the request reads as a question (spike), but the answer is clear and the
  fix is small. → assumption: type changed to `fix`, so the ticket delivers the change rather than a
  report. Reopen as a spike if only the explanation was wanted.
- [deferred] Should an already-connected blotter drop rows when tables are cleaned? → safe to
  defer: it needs a new signal from oms-core, and reloading the blotter is enough for the cleanup
  case the requester described.
