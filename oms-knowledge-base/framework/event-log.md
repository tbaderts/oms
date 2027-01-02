---
type: Architecture
title: "Event Log"
description: "The order_events table: how OrderEventAppender appends an event, how versions and command ids stay unique, monthly partitions, append-only rules, who reads the log and the check that it matches the orders."
tags: [event-log, event-sourcing, order-events, partitioning, reconciliation, audit]
status: stable
updated: "2027-01-02T08:23:28Z"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T22:52:13Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OrderEventAppender.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/model/OrderEvent.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OrderReplayService.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/reconciliation/EventLogReconciler.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/reconciliation/EventLogCoverageCheck.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/archive/PartitionMaintenance.java"
  - resource: "repo:oms-core/src/main/resources/db/changelog/017-partition-order-events.yaml"
  - resource: "repo:oms-core/src/main/resources/db/changelog/033-order-event-keys-recorded-at.yaml"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/OrderEventAppenderTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/PartitionUniquenessIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/EventLogReconcilerIntegrationTest.java"
relations:
  specifies: [/capabilities/event-sourcing-and-replay.md]
  decidedBy: [ADR-002]
---
# Event Log

The table `order_events` holds one row for every change of an order: the command, the order after the change
and who caused it. It is the audit trail, the source for replay and rebuilds, and the source of the published
order messages. The fields are described on [Order Event](../domain/model/order-event.md), the principles on
[Event Sourcing](../architecture/concepts/event-sourcing.md).

## Appending an event

`OrderEventAppender` is the only class that writes events. The append runs in the command's transaction.

1. It takes the next version, the order's `version` plus 1, and sets it on the order.
2. It computes `changes`: the fields that differ from the order as the command loaded it.
3. It writes the row with the command, the full order snapshot, the resulting state and the metadata.
4. It stages the outbox rows. An order row, or the row of a fill, only points at the event, so the snapshot is
   stored once and the relay builds the message when it publishes. The message for an execution that was taken
   off (busted, whacked or corrected) is stored in its row.

One command can append events on several orders of a tree in the same transaction: a change of a market order
also on its client order, a cancel or price replace of a client order also on its open market orders. Each
further event names the event that caused it. See
[Order Tree Handling](../domain/concepts/order-tree.md).

## Unique versions and command ids

Two rules protect the log. PostgreSQL cannot enforce them on a table that is partitioned by time, so they are
enforced on the small table `order_event_keys`. Triggers on `order_events` keep it in step.

| Constraint | Protects against | Result |
|---|---|---|
| `uq_order_events_order_id_version` | Two writers taking the same version | Concurrency failure: the loser rolls back and can be retried |
| `uq_order_events_order_id_command_id` | The same command applied twice | `DuplicateCommandException`: the command is refused as a repeat, or as a [conflict](../architecture/concepts/idempotence.md#same-id-other-content) when another order of the tree holds the id |

The order row is normally locked before the append, so these constraints are the second line of defence. See
[Transaction Handling](../architecture/patterns/transaction-handling.md) and
[Idempotence](../architecture/concepts/idempotence.md).

## Partitions

`order_events` has one partition per month of `time_stamp` (UTC), named `order_events_pYYYYMM`, and
`order_events_default` for every other time. `PartitionMaintenance` runs every hour on the scheduler leader.

- It creates the current month and the next two (`oms.partitions.months-ahead`).
- It drops a past month once retention has emptied it. The default partition is never dropped.

| Index | Used by |
|---|---|
| `(order_id, version)` | Replay and the outbox relay |
| `(order_id, command_id)` | The check for repeated commands |
| `(order_id, exec_id)` | Events about one execution |
| `(correlation_id)` | One business flow |
| `(time_stamp)` | The newest events |

No index covers `root_order_id`: nothing in the OMS queries by it, and each index costs time on every write. A
manual query for a whole tree is slow on a large table; go through the `order_id`s of the tree.

The `id` is the `eventId` of the Kafka messages. It comes from `order_event_seq` one at a time, while the
order tree is locked, so within a tree ids rise in commit order
([Event Sourcing](../architecture/concepts/event-sourcing.md#version-and-event-id)).

## Append-only rule

Events are never updated, and schema changes never rewrite stored rows: older snapshots are brought up to date
when they are read. This is a rule of the code, not a database permission. Rows leave the table in one way
only: retention deletes the history of an order that has been CLOSED for 30 days
(`oms.retention.closed-order-days`), after checking that the replica holds it. The replica keeps it. See
[Retention and Archive](../architecture/concepts/retention-and-archive.md).

## Reading the log

These parts of oms-core read events. The reconciler is described below.

- **Queries.** `GET /api/query/orders/{orderId}/events` returns the log of one order
  ([Query API](../domain/interfaces/query-api.md#order-event-log)).
- **The outbox relay** builds an order message from the event a row points at. An execution message comes from the
  stored execution, with the account from the event.
- **Replay.** `OrderReplayService` returns an order as of any version.
- **Commands.** The repeat check looks for the command id, and `PendingRequestResolver` for the client's latest
  replace request. Neither decodes a snapshot.
- **Retention.** `RetentionJob` finds the orders to delete by the time of their `CLOSE` event.

The first three decode the snapshot through `OrderSnapshotCodec`, which upcasts older rows. Replay, schema versions
and the reasons not to use the table as a feed are on
[Event Sourcing](../architecture/concepts/event-sourcing.md).

## Checking the log against the orders

`EventLogReconciler` checks every 5 minutes, on the scheduler leader, that the log and `orders` agree. It
reports and never repairs. The gauges are `oms.event_log.inconsistent` and `oms.event_log.gaps`. For the
version check it reads `order_event_keys`, whose column `recorded_at` tells which orders changed since the last
run, so it does not have to read the events. The checks and their limits are on
[Event Sourcing](../architecture/concepts/event-sourcing.md), the reaction in the
[runbook](../infrastructure/observability.md#oms-event-log-inconsistent).

## Related

- [Core Architecture](core-architecture.md), [State Store](../architecture/concepts/state-store.md)
- [Event Sourcing and Replay](../capabilities/event-sourcing-and-replay.md)
- [ADR-002 Event Sourcing](../architecture/decisions/ADR-002-event-sourcing.md)
