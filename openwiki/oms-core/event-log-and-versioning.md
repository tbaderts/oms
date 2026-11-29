---
type: system
title: Event Log, Versioning and Replay
description: How oms-core records each order change as a versioned order_events row with a full snapshot. Covers how concurrent writers and duplicate commands are caught by unique keys, how order history is replayed and queried, and how a background reconciler checks the log against the orders table.
tags: [oms-core, event-sourcing, order-events, versioning, replay, reconciliation, concurrency]
verified:
  - by: openwiki/0.5.1
    at: 2026-11-28T15:24:01.330Z
sources:
  - id: openwiki-source-f1635bed3da682a2783fadf6
    resource: repo://oms-contracts/src/main/openapi/oms-query-api.yml
  - id: openwiki-source-47acaa0e75ea2d6cda93bfc0
    resource: repo://oms-core/src/main/java/org/example/oms/model/Event.java
  - id: openwiki-source-61fc9c26a2115ea7afb146b1
    resource: repo://oms-core/src/main/java/org/example/oms/model/OrderEvent.java
  - id: openwiki-source-95d1e1a66358a584981cf13e
    resource: repo://oms-core/src/main/java/org/example/oms/service/OrderEventAppender.java
  - id: openwiki-source-5565377e4de6bde9e2f57940
    resource: repo://oms-core/src/main/java/org/example/oms/service/OrderReplayService.java
  - id: openwiki-source-f3b876836c3af64ee2b067aa
    resource: repo://oms-core/src/main/java/org/example/oms/service/reconciliation/EventLogReconciler.java
  - id: openwiki-source-f14bc928b802751eba1fc637
    resource: repo://oms-core/src/main/java/org/example/oms/service/WriterSchemaIds.java
  - id: openwiki-source-799b95ba236766659fcedc54
    resource: repo://oms-core/src/main/resources/db/changelog/017-partition-order-events.yaml
generated: { by: "claude-code", at: "2026-11-28T15:24:01.330Z" }
---

# Event Log, Versioning and Replay

oms-core keeps two views of every order, written in the same transaction:

- **`orders`**: the current state, used by commands and queries.
- **`order_events`**: an append-only log with one row per change, sequenced per order by `version`.

The log is not folded from deltas. Each row stores the **full order snapshot** that change produced,
so any past state is one indexed lookup away. Orders are small, so storing whole snapshots is cheap.

## OrderEventAppender: the single write point

Every path that changes an order calls `OrderEventAppender` inside the caller's transaction:

| Method | Used for | Writes |
|---|---|---|
| `appendOrderEvent(order, event, command)` | create, accept, reject, cancel, expire, close… | event row + outbox pointer to `oms_orders` |
| `appendExecutionEvent(order, execution, event, command)` | a fill | the above + `execution.recordApplied(version, key)` + outbox pointer to `oms_executions` |
| `appendExecutionLifecycleEvent(order, execId, event, command)` | bust / correct / whack | the above for the order + execution status transition + an `OrderExecution` with ExecType H/G staged to `oms_order_executions` |
| `stageMessage(StagedMessage)` | projections | an outbox row with an Avro payload |

Because one class writes both the event row and the outbox row, the log and the published stream
cannot drift apart. Before the appender existed, only the create path wrote events. Publication is
described in [Transactional Outbox and Kafka Publishing](outbox-and-kafka-publishing.md).

### What an event row holds

`model/OrderEvent` maps to `order_events`:

| Column | Content |
|---|---|
| `order_id`, `version` | The order and its event sequence number, starting at 1 |
| `event` | `Event` enum, stored by name: `NEW_ORDER`, `ACK`, `PARTIAL_FILL`, `FILL`, `CXL`, `REJ`, `CXL_REQUEST`, `CXL_REJ`, `EXP`, `CLOSE`, `EXEC_BUST`, `EXEC_CORRECT`, `EXEC_WHACK`, … |
| `transaction` (jsonb) | The command that caused the change |
| `command_id`, `correlation_id`, `causation_id` | The command's header ids |
| `exec_id` | The execution the event is about, if any (SPEC-0044) |
| `resulting_state` | Order state after the change |
| `order_snapshot` (jsonb) | Full `Order` after the change |
| `changes` (jsonb) | Field diff from the order as this transaction loaded it (`OrderChanges.diff`) |
| `principal`, `source` | From the `CommandOrigin` bound by the dispatcher |
| `schema_version` | `OrderEventSchemaVersion.CURRENT` (1) for the JSON shape of command and snapshot |
| `time_stamp` | Append time, and the partition key |

`Event` values may be added freely, but existing ones must never be renamed. A second event in the
same transaction diffs against the first one's result, because `LoadedOrders.remember` tracks what
was loaded and what was saved.

## Versioning

The **order version is the version of its latest event** (SPEC-0027). The appender sets
`version = order.txNr + 1` and writes it back to `order.txNr`, so the orders row, the snapshot and the
published `OrderMessage` all carry the same number. Clients see it as `eventVersion`:

- In command results, for read-your-writes.
- In search results.

Clients send it back as `expectedVersion` to make a command conditional. See
[Command Intake and Dispatch](command-processing.md).

### Unique keys and what a violation means

The appender inserts with `saveAndFlush`, so a conflict surfaces immediately. Two constraints decide
what a violation means:

| Constraint | Meaning | Mapped to |
|---|---|---|
| `uq_order_events_order_id_version` | Another writer took this order's next version first | `OptimisticLockingFailureException`. The whole command rolls back: a 409 `concurrent-modification` on REST, an unbounded retry on Kafka |
| `uq_order_events_order_id_command_id` | Two deliveries of the same command both passed the dedup lookup | `DuplicateCommandException`, the same refusal as the lookup |

`order_events` is partitioned by month on `time_stamp` (changelog 017, SPEC-0052). PostgreSQL only
enforces uniqueness on a partitioned table if the partition key is part of it, which would let a
version repeat across months. The keys therefore live in a separate table, **`order_event_keys`**. A
trigger writes it in the same statement as the event, under the **same constraint names**, so the
appender's mapping still works. See [Persistence, Partitioning and Archiving](persistence-and-archiving.md).

## Replay

`OrderReplayService` is read-only:

- `replay(orderId)` / `replayAt(orderId, version)`: the snapshot of the latest event at or before
  `version`, copied with `txNr` set to the event version. Older snapshots predate SPEC-0027 and carry
  an older counter.
- `executionsAt(orderId, version)`: the executions applied at or before that version and not
  busted or corrected by then. Together with `replayAt`, this gives an order and its fills as of any
  version.
- `history(orderId)`: every event, in version order.
- `isContiguous(orderId)`: whether versions run 1..n with no gap. A gap means a change was applied
  without being recorded, and the unique key alone cannot detect that.

Comparing `replay` with the live `orders` row is the cheap way to find a code path that mutated an
order without appending an event.

The same history is available over HTTP at `GET /api/query/orders/{orderId}/events`, optionally
filtered by `execId`. The command log is at `GET /api/query/orders/{orderId}/commands`.

## Runtime reconciliation

`EventLogReconciler` checks architecture policy P-05 continuously (SPEC-0049). Every
`oms.reconciliation.interval-ms` (5 min; first run after 1 min) it runs **on the scheduler leader
only**. It samples the 50 orders with the newest events plus 10 from a random starting id, and checks
each one in a repeatable-read, read-only snapshot:

- **Consistency:** the `orders` row equals the latest snapshot. Instants are compared to the
  microsecond, which is what Postgres stores.
- **Contiguity:** there is no version gap.

It sets the gauges `oms.event_log.inconsistent` and `oms.event_log.gaps` from the latest run,
increments the counter `oms.event_log.sampled`, and logs each finding at WARN. It **reports and never
repairs**. Disable it with `oms.reconciliation.enabled=false`. Leadership is described in
[Persistence, Partitioning and Archiving](persistence-and-archiving.md).

## Writer schema ids

Projection payloads in the outbox are Avro bytes. When an outbox row is staged, `WriterSchemaIds`
attaches the Schema Registry id of the schema used to encode it (subject `<topic>-value`). Later the
relay can resolve old bytes against a newer record version. Staging **never waits for the registry**:

- On a cache miss the id is null, and a single background thread looks it up for later rows.
- A failed lookup is not retried for a minute.
- When `auto.register.schemas` is on, the lookup also registers the schema.

So the registry cannot slow down or fail a command.

## Tests

In `oms-core/src/test/java/org/example/oms`:

- Event log: `integration/EventSourcingIntegrationTest`, `integration/EventMetadataIntegrationTest`,
  `integration/OrderVersionIntegrationTest`, `integration/OrderVersionTwoInstanceIntegrationTest`.
- Reconciler: `integration/EventLogReconcilerIntegrationTest`.
- Partitioning: `integration/PartitionUniquenessIntegrationTest`.
- Replay: `replay/ReplayHarnessIntegrationTest`, which replays recorded flows and diffs snapshots.
- Schema version: `model/OrderEventSchemaVersionTest`.
