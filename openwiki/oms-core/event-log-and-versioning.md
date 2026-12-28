---
type: system
title: Event Log, Versioning and Replay
description: How oms-core records each order change as a versioned order_events row with a full snapshot. Covers how concurrent writers and duplicate commands are caught by unique keys, how order history is replayed and queried, and how a background reconciler checks the log against the orders table.
tags: [oms-core, event-sourcing, order-events, versioning, replay, reconciliation, concurrency]
sources:
  - id: openwiki-source-f1635bed3da682a2783fadf6
    resource: repo://oms-contracts/src/main/openapi/oms-query-api.yml
  - id: openwiki-source-9730f126165a1ae6e1efee87
    resource: repo://oms-core/src/main/java/org/omslab/core/model/Event.java
  - id: openwiki-source-a4bec427e28e11623830161c
    resource: repo://oms-core/src/main/java/org/omslab/core/model/OrderEvent.java
  - id: openwiki-source-7a1bd1e33ab587c24488fbfd
    resource: repo://oms-core/src/main/java/org/omslab/core/model/OrderEventSchemaVersion.java
  - id: openwiki-source-10363aff9895c1f393fc183b
    resource: repo://oms-core/src/main/java/org/omslab/core/service/eventlog/OrderSnapshotCodec.java
  - id: openwiki-source-e7a308139187152c5ec0b42f
    resource: repo://oms-core/src/main/java/org/omslab/core/service/eventlog/SnapshotUpcasters.java
  - id: openwiki-source-186cf317ae9656ec91f4b6e6
    resource: repo://oms-core/src/main/java/org/omslab/core/service/OrderEventAppender.java
  - id: openwiki-source-4f74eafa1cb089165de4e195
    resource: repo://oms-core/src/main/java/org/omslab/core/service/OrderReplayService.java
  - id: openwiki-source-1d02836e91b41f4b3760f08a
    resource: repo://oms-core/src/main/java/org/omslab/core/service/reconciliation/EventLogCoverageCheck.java
  - id: openwiki-source-124758774080ad0fd65d4985
    resource: repo://oms-core/src/main/java/org/omslab/core/service/reconciliation/EventLogReconciler.java
  - id: openwiki-source-74b7dedd96124e6f5dd24a01
    resource: repo://oms-core/src/main/java/org/omslab/core/service/WriterSchemaIds.java
  - id: openwiki-source-799b95ba236766659fcedc54
    resource: repo://oms-core/src/main/resources/db/changelog/017-partition-order-events.yaml
  - id: openwiki-source-d7dba0e03c2c6b768939a710
    resource: repo://oms-core/src/main/resources/db/changelog/023-order-trees.yaml
  - id: openwiki-source-ba01482498ed55ed947ba968
    resource: repo://oms-core/src/main/resources/db/changelog/024-pending-replace.yaml
  - id: openwiki-source-c06033dc160d15eac5428745
    resource: repo://oms-core/src/main/resources/db/changelog/031-order-notional.yaml
  - id: openwiki-source-47a300724c53ecb3a432e093
    resource: repo://oms-core/src/main/resources/db/changelog/033-order-event-keys-recorded-at.yaml
generated: { by: "claude-code", at: "2026-12-28T18:47:55.067Z" }
verified:
  - by: openwiki/0.11.0
    at: 2026-12-28T18:47:55.067Z
---

# Event Log, Versioning and Replay

oms-core keeps two views of every order, written in the same transaction:

- **`orders`**: the current state, used by commands and queries.
- **`order_events`**: an append-only log with one row per change, sequenced per order by `version`.

The log is not folded from deltas. Each row stores the **full order snapshot** that change produced,
so any past state is one indexed lookup away. Orders are small, so storing whole snapshots is cheap.
[ADR-008](../../oms-knowledge-base/architecture/decisions/ADR-008-no-event-sourcing-framework.md)
records why oms-core uses no event-sourcing framework.

## Tables of the write side

```mermaid
erDiagram
  orders ||--o{ order_events : "order_id"
  orders ||--o{ executions : "order_id"
  orders ||--o{ orders : "parent_order_id (tree)"
  order_events ||--|| order_event_keys : "same insert (trigger)"
  order_events ||--o{ outbox : "pointer: order_id + aggregate_version"
  executions ||--o{ outbox : "pointer: order_id + exec_id"
  orders ||--o{ command_log : "order_id"
  executions ||--o| order_execution_projection : "order_id + execid"

  orders {
    bigint id PK
    string order_id UK
    string session_id "UK with cl_ord_id"
    string cl_ord_id
    string root_order_id
    string parent_order_id
    string leg "CLI or MKT"
    bigint tx_nr "version = latest event"
    decimal place_qty
    decimal notional "sum of last_qty x last_px"
    decimal avg_px
    decimal pending_order_qty
    decimal pending_price
  }
  order_events {
    bigint id PK
    string order_id
    bigint version "UK with order_id"
    string event
    string command_id "UK with order_id"
    string exec_id
    jsonb order_snapshot
    int schema_version
    jsonb changes
    string root_order_id
    string caused_by_order_id
    bigint caused_by_version
    timestamp time_stamp "partition key"
  }
  order_event_keys {
    string order_id
    bigint version
    string command_id
    timestamp recorded_at
  }
  executions {
    bigint id PK
    string order_id "UK with execid"
    string execid
    string status "APPLIED, BUSTED, CORRECTED"
    bigint order_version
    bigint busted_at_version
    string exec_ref_id
    string root_order_id
  }
  outbox {
    bigint id PK
    string aggregate_type
    string aggregate_id "Kafka key = root order"
    string order_id
    string exec_id
    bigint aggregate_version
    string topic
    bytes payload "projections only"
    string correlation_id
    string trace_parent
  }
  command_log {
    bigint id PK
    string command_id
    string order_id
    string outcome
    jsonb payload "when not applied"
    bigint event_version
  }
  order_execution_projection {
    bigint id PK
    string order_id
    string execid
    bigint order_version
  }
```

`orders` is the current state and `order_events` its history; both carry the same version number. The
outbox mostly holds **pointers** (SPEC-0047): the relay reads the order back from the event's snapshot
and the fill from `executions`, so nothing is serialized twice. Only projection payloads carry bytes.

One more write-side table is not drawn: `held_command_keys` lists the order trees held behind a
dead-lettered command (changelog 035, SPEC-0149). See
[Kafka Error Policy](../integrations/kafka-error-policy-and-dead-letters.md).

## OrderEventAppender: the single write point

Every path that changes an order calls `OrderEventAppender` inside the caller's transaction:

| Method | Used for | Writes |
|---|---|---|
| `appendOrderEvent(order, event, command)` | create, accept, reject, cancel, expire, close, replace… | event row + outbox pointer to `oms_orders` |
| `appendOrderEvent(order, event, command, cause)` | a client order's change caused by one of its market orders (SPEC-0022) | as above, with `caused_by_order_id`/`caused_by_version` |
| `appendFollowUpEvent(order, event, command, cause)` | a second event of the same order from the same command: a client's pending cancel or replace resolving (SPEC-0023) | as above, without `command_id`, which the first event already holds |
| `appendExecutionEvent(order, execution, event, command)` | a fill | the above + `execution.recordApplied(version, key)` + outbox pointer to `oms_executions` |
| `recordExecutionLifecycle(order, execId, event, command, correcting)` | bust / whack / correct (SPEC-0030) | event row for the order + execution status transition (`busted_at_version`) + the reversed execution as ExecType H or G with `execRefId`, staged to `oms_executions`; for a correction also the correcting execution, saved APPLIED and published by pointer. The `OrderExecution` record is staged by the projection (`ProjectTask`) |
| `stageMessage(StagedMessage)` | projections | an outbox row with an Avro payload |

Because one class writes both the event row and the outbox row, the log and the published stream
cannot drift apart. Before the appender existed, only the create path wrote events. Publication is
described in [Transactional Outbox and Kafka Publishing](outbox-and-kafka-publishing.md).

### What an event row holds

`model/OrderEvent` maps to `order_events`:

| Column | Content |
|---|---|
| `order_id`, `version` | The order and its event sequence number, starting at 1 |
| `event` | `Event` enum, stored by name. Order events: `NEW_ORDER`, `ACK`, `PARTIAL_FILL`, `FILL`, `CXL`, `REJ`, `CXL_REQUEST`, `CXL_REJ`, `EXP`, `CLOSE`, `REPLACE_REQUEST`, `REPLACE`, `REPLACE_REJ`, `EXEC_BUST`, `EXEC_CORRECT`, `EXEC_WHACK`. Client-order events caused by a market order: `PLACE`, `CHILD_REJ`, `CHILD_CXL`, `CHILD_EXP`, `CHILD_CXL_REJ`, `CHILD_REPLACE`, `CHILD_REPLACE_REJ`, `CHILD_EXEC_BUST`, `CHILD_EXEC_CORRECT` |
| `transaction` (jsonb) | The command that caused the change |
| `command_id`, `correlation_id`, `causation_id` | The command's header ids. A command sent without a correlation id gets the root order's id (SPEC-0145) |
| `exec_id` | The execution the event is about, if any (SPEC-0044) |
| `resulting_state` | Order state after the change |
| `order_snapshot` (jsonb) | Full `Order` after the change, encoded by `OrderSnapshotCodec` |
| `changes` (jsonb) | Field diff from the order as this transaction loaded it (`OrderChanges.diff`) |
| `principal`, `source` | From the `CommandOrigin` bound by the dispatcher |
| `root_order_id` | The order's tree root, its own id for a root (SPEC-0022). Null on older rows |
| `caused_by_order_id`, `caused_by_version` | On a client order's event: the market order event that caused it. Null otherwise |
| `schema_version` | `OrderEventSchemaVersion.CURRENT` (2) for the JSON shape of command and snapshot. Null on the oldest rows, which count as version 1 |
| `time_stamp` | Append time, and the partition key |

`Event` values may be added freely, but existing ones must never be renamed. A second event in the
same transaction diffs against the first one's result, because `LoadedOrders.remember` tracks what
was loaded and what was saved.

### Old snapshots are upcast on read

Stored rows never change, but the shape of `Order` does. Every reader decodes a snapshot through
`OrderSnapshotCodec` (SPEC-0111), which brings the JSON from the row's `schema_version` to the current
one, step by step. The only step so far, `TxNrIsEventVersionStep` (1 → 2), sets `txNr` to the event's
version, because rows from before SPEC-0027 hold an older counter. A row newer than the build can read
is refused with `UnsupportedEventSchemaVersionException` rather than misread.

To change the shape, raise `OrderEventSchemaVersion.CURRENT` and register one step in
`SnapshotUpcasters`. A chain with a missing step stops the application from starting.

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
  `version`, decoded and upcast. A snapshot from before the running notional (SPEC-0143) gets it from
  the executions in force at that version.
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
only**, in two parts.

**Every changed order** (`EventLogCoverageCheck`, SPEC-0147). For each order that got an event since
the last run, `orders.tx_nr` must be the highest version and the versions must run from 1 without a
gap. The check reads only `order_event_keys` and `orders`, found through `recorded_at`, so it stays
cheap. The first run looks back one hour; later runs overlap the last one by two minutes, because a
transaction may commit after its `recorded_at`.

**A sample.** The 50 orders with the newest events plus 10 from a random starting id are compared in
full, each in a read-only snapshot:

- **Consistency:** the `orders` row equals the latest snapshot. Instants are compared to the
  microsecond, which is what Postgres stores.
- **Notional:** the running notional equals the sum over the applied executions (SPEC-0143).
- **Contiguity:** there is no version gap.

The sample finds what versions cannot show, such as a row changed without an event.

The gauges `oms.event_log.inconsistent` and `oms.event_log.gaps` hold what the latest run found, and
`oms.event_log.covered` and `oms.event_log.sampled` count the orders checked. Findings are logged at
WARN, and any finding raises the alert `oms-event-log-inconsistent`. It **reports and never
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

In `oms-core/src/test/java/org/omslab/core`:

- Event log: `integration/EventSourcingIntegrationTest`, `integration/EventMetadataIntegrationTest`,
  `integration/OrderVersionIntegrationTest`, `integration/OrderVersionTwoInstanceIntegrationTest`.
- Reconciler: `integration/EventLogReconcilerIntegrationTest`,
  `integration/EventLogCoverageIntegrationTest`.
- Upcasting: `integration/SnapshotUpcastIntegrationTest`.
- Partitioning: `integration/PartitionUniquenessIntegrationTest`.
- Replay: `replay/ReplayHarnessIntegrationTest`, which replays recorded flows and diffs snapshots.
- Schema version: `model/OrderEventSchemaVersionTest`.
- Tree columns: `integration/OrderTreeMigrationIntegrationTest`, `integration/OrderTreeRippleIntegrationTest`.
