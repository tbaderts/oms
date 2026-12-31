---
type: Architecture
title: "Event Sourcing and Aggregates"
description: "How the OMS applies event sourcing: current state and an append-only event log written together, a full snapshot in every event, the order as the aggregate with its executions inside it, the order tree as the consistency boundary, replay, reconciliation, and schema versions with upcasting."
tags: [event-sourcing, aggregate, order-events, snapshot, replay, upcasting, schema-version, reconciliation]
status: stable
updated: "2026-12-31T08:37:48Z"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T22:47:25Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OrderEventAppender.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OrderReplayService.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/tree/RippleToParentTask.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/tree/FanOutToChildrenTask.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/eventlog/OrderSnapshotCodec.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/eventlog/SnapshotUpcasters.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/reconciliation/EventLogReconciler.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/EventSourcingIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/eventlog/SnapshotUpcastRecipeTest.java"
relations:
  specifies: [/capabilities/event-sourcing-and-replay.md]
  decidedBy: [ADR-002, ADR-008, ADR-009]
---
# Event Sourcing and Aggregates

This page covers the principles: what an event is, what one aggregate is, and how the log is read
again. The table, the append step and the partitions are on
[Event Log](../../framework/event-log.md), and the fields on
[Order Event](../../domain/model/order-event.md). Decisions:
[ADR-002](../decisions/ADR-002-event-sourcing.md) (event sourcing) and
[ADR-008](../decisions/ADR-008-no-event-sourcing-framework.md) (no framework).

## Principles

The OMS keeps the current state and its history side by side, and writes both in one transaction.

- **State and log.** `orders` and `executions` hold the current state. `order_events` holds one row per
  change of an order. A command loads the row in `orders`; it does not rebuild the order from events.
- **Every change appends an event.** `OrderEventAppender` is the only writer of the log (policy P-05).
- **An event holds the whole order after the change** (the snapshot), what changed, and the command that
  caused it. So replay is a lookup and not a fold, and there is no separate snapshot store.
- **An event is never updated or deleted.** The one exception is archiving, which moves an order as a whole
  to the replica ([Retention and Archive](retention-and-archive.md)).
- **A refused command appends nothing.** It is recorded in the
  [command log](../../domain/model/command-log.md).

## The aggregate: one order with its executions

An aggregate is one order. It has its own event stream (`order_id`) with versions 1, 2, 3 and so on,
without gaps. The version of its latest event is `orders.version`.

**Executions are part of the order** and have no stream of their own. An execution is identified within
its order by `(orderId, execId)`. A fill, bust or correction is an event of the order, and
`order_events.exec_id` names the execution. The reasons:

- **The invariant spans both.** The filled quantity must not exceed the order quantity, and `cumQty`,
  `leavesQty` and `avgPx` must agree with the executions. That needs one transaction and one lock.
- **One sequence tells what came first**, for example a fill or a cancel. Two streams would lose that.
- **One fact is recorded once.** An execution stream would hold each fill a second time.

## The consistency boundary: the order tree

A [client order and its market orders](../../domain/concepts/order-tree.md) are separate aggregates with
separate streams, but one command may change several of them in one transaction, under the lock of the
tree's root.

| Command | First event | Events on related orders |
|---|---|---|
| Placement | the new market order | the client order (`PLACE`) |
| Fill, bust, whack, correction; the venue's reject and its answers to a cancel or replace; an expiry | the market order | its client order, where the change affects it (`RippleToParentTask`) |
| An administrative close | the market order | its client order, only if the close leaves no market order to answer the client's pending cancel or replace; that request is then resolved |
| A client's cancel request, or a replace request that changes the price | the client order | each open market order; for a replace, only those whose order type has a price (`FanOutToChildrenTask`) |

- **Each changed order gets its own event.** An event on a related order names its cause in
  `caused_by_order_id` and `caused_by_order_version`. `root_order_id` joins the events of a tree.
- **This is on purpose more than one aggregate per transaction.** A client order never disagrees with its
  market orders, and no process has to repair it later. The cost is that one tree handles one command at a
  time ([Lock order](../patterns/transaction-handling.md#order-in-which-rows-are-locked)).

## What a command writes

One transaction holds all of this, so none of it can exist without the rest:

- the rows in `orders` and `executions`;
- the events, with their keys in `order_event_keys`;
- the [outbox messages](../../domain/model/outbox-message.md) that announce them;
- the `APPLIED` row of the command log.

`OrderEventAppender` gives the event the order's `version` plus 1 and sets it on the order. Two writers that
start from the same version cannot both commit: the unique key on `(order_id, version)` stops the second.

## Version and event id

An event has two numbers. They answer different questions, so neither replaces the other.

| | `version` | `eventId` |
|---|---|---|
| What it is | the event's place in its order's stream | the id of the row in `order_events` |
| Unique | within the order | over all orders |
| Gaps | never | yes, after a rollback |
| Use it to | order changes, drop late ones, state what a command expects | find the event behind a message |

**`eventId` rises in commit order within an order tree.** It is drawn while the tree is locked, from a
sequence that all instances share and that hands out one number at a time.

## Replay: rebuilding an order from its events

`OrderReplayService` answers questions about the past from the log.

| Method | Answer |
|---|---|
| `replay(orderId)` | the order after its latest event |
| `replayAt(orderId, version)` | the order after that version |
| `executionsAt(orderId, version)` | the executions that counted at that version |
| `history(orderId)` | all events, in order |
| `isContiguous(orderId)` | whether the versions run from 1 without a gap |

Three production readers decode stored snapshots, all through `OrderSnapshotCodec`: replay, the event
history of the [Query API](../../domain/interfaces/query-api.md) (`OrderSnapshotDtoConverter`) and the
outbox relay (`OutboxPayloads`). `ReplayHarnessIntegrationTest` checks in the build that the log reproduces the state.

## The log is not a feed

**Never read new events by polling `order_events.id` or `outbox.id`.** A reader that remembers the highest
id it has seen will miss events: two order trees are changed at the same time, so a transaction with a lower
id can commit after one with a higher id.

- **To follow changes, consume the Kafka topics** ([Message API](../../domain/interfaces/message-api.md)).
  They carry each order's changes in version order.
- **Within one order, use `version`.** It is the only order that has a meaning.
- The outbox relay may use `outbox.id`, because it orders rows only within one key and those are written
  under the tree's lock. It deletes what it has sent and so remembers no position.

## Reconciliation of state and log

`EventLogReconciler` checks in production that `orders` and `order_events` agree. It runs on the scheduler
leader, reports and never repairs.

| Check | Orders | What it compares |
|---|---|---|
| Coverage (`EventLogCoverageCheck`) | every order with a new event since the last run | `orders.version` is the highest version, and there is no gap |
| Sample | the 50 most recent, and 10 in a row from a random place | the order row equals the latest snapshot; the notional equals the sum of the executions; there is no gap |

Coverage cannot see a row that was changed *without* an event. Only the sample can.

| Setting (`oms.reconciliation.*`) | Default |
|---|---|
| `interval-ms`, `initial-delay-ms` | 300000, 60000 |
| `recent`, `random` | 50, 10 |
| `coverage.lookback`, `.overlap`, `.window`, `.max-logged` | 1h, 2m, 10m, 20 |

The gauges `oms.event_log.inconsistent` and `oms.event_log.gaps` show the result, and the alert
`oms-event-log-inconsistent` fires on it ([Observability](../../infrastructure/observability.md)).

## Schema versions of stored events

A stored snapshot and command are JSON of the model classes of their time. `Order` ignores unknown
properties, so a renamed field would be lost silently. Every row therefore records the version of its
JSON, and older rows are upcast when they are read. Stored rows are never rewritten.

- **`order_events.schema_version`** holds the version. Null means 1.
- **The current version is 1.** `OrderEventSchemaVersion.CURRENT` is the only place that defines it. The
  numbering started again in December 2026, when changelog 039 refused every database with older events.
- **Steps.** Each step turns the JSON of one version into the next. `SnapshotUpcasters.STEPS` registers them and
  `SnapshotUpcastChain` applies them. There are none yet.
- **`OrderSnapshotCodec` is the only encoder and decoder.** `OrderEvent.orderSnapshot` is a raw string, so
  no code gets an `Order` from a row without it. It keeps every digit of a decimal.
- **The chain is checked at start-up.** A missing step, two steps from one version, or a step beyond
  `CURRENT` stops the application.

The version covers the stored command too, but no command shape has changed yet, so there are no command
steps.

## A row newer than the build

An older build can meet newer rows, for example during a rollback. `OrderSnapshotCodec` refuses them with
`UnsupportedEventSchemaVersionException` before it parses the JSON.

| Reader | What happens |
|---|---|
| Query API | 500 `urn:oms:error:unsupported-event-schema-version`, with `storedVersion` and `currentVersion` |
| Outbox relay | the message is retried, then dead-lettered and parked; nothing wrong is published |
| Reconciliation | the run fails and is logged |

## Changing the shape of the order

**A new field needs no new version.** Older builds ignore it, and a new version would make them refuse the
row. A reader must cope with its absence: a snapshot without `notional` decodes with 0, and
`OrderReplayService.replayAt` takes the sum of the executions instead.

A renamed, removed or retyped field of `Order` needs a step:

1. Increment `OrderEventSchemaVersion.CURRENT`.
2. Write a `SnapshotUpcastStep` whose `fromVersion()` is the old version, and add it to
   `SnapshotUpcasters.STEPS`.
3. Commit a golden fixture of the old shape under
   `oms-core/src/test/resources/fixtures/order-events/`.
4. Test it as `SnapshotUpcastRecipeTest` does: every fixture is upcast, the value is under its new name and
   type, and no value is lost.
5. Add the step to [Schema versions of stored events](#schema-versions-of-stored-events).

## After a rollback: repair the notional

`orders.notional` is the running sum behind `avgPx` (changelog 031). A build from before it applies fills
without moving it, and the next fill on a newer build would then store and publish a wrong `avgPx`.

- **Never run the two kinds of build together.** Stop every old instance before the upgrade.
- **After a rollback to such a build**, changelog 031 does not run again at the next upgrade. With every
  instance stopped, and before the new build starts, run
  `UPDATE orders SET notional = 0 WHERE notional <> 0`, then the two `UPDATE` statements of changelog 031.
  Do not rely on the reconciler to find such orders: it checks a sample.
- **Archived market orders** have no executions on the primary any more. So this repair leaves their fills out,
  and the notional of their client order becomes too low. The reconciler does not compare the notional of such
  an order. The replica still has the executions.

Tests: `EventSourcingIntegrationTest`, `OrderEventAppenderTest`, `OrderReplayServiceTest`,
`EventLogCoverageIntegrationTest`, `EventLogReconcilerIntegrationTest`, `SnapshotUpcastChainTest`,
`OrderSnapshotCodecTest`.
