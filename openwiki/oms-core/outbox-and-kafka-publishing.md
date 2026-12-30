---
type: system
title: Transactional Outbox and Kafka Publishing
description: How oms-core gets committed state changes onto Kafka without loss or reordering. Covers outbox rows staged in the command transaction, the single leader relay that drains them per aggregate, nudges, pointer rows, retry, parking and dead-lettering, topic keys, and topic provisioning.
tags: [oms-core, outbox, kafka, ordering, reliability, leadership, spec-0026, spec-0047, spec-0048]
sources:
  - id: openwiki-source-c7a8b33f897543db671ca629
    resource: repo://oms-core/src/main/java/org/omslab/core/api/RedriveController.java
  - id: openwiki-source-8bf6f0cbb86dfd4cd2ef95c5
    resource: repo://oms-core/src/main/java/org/omslab/core/config/KafkaTopicProvisioner.java
  - id: openwiki-source-42bb7054c66663d272f0ecd8
    resource: repo://oms-core/src/main/java/org/omslab/core/model/OutboxMessage.java
  - id: openwiki-source-388d853b9362afe6e563e5c3
    resource: repo://oms-core/src/main/java/org/omslab/core/repository/OutboxRepository.java
  - id: openwiki-source-629a03eeb441a60f9881db9b
    resource: repo://oms-core/src/main/java/org/omslab/core/service/MessagePublisher.java
  - id: openwiki-source-186cf317ae9656ec91f4b6e6
    resource: repo://oms-core/src/main/java/org/omslab/core/service/OrderEventAppender.java
  - id: openwiki-source-eb0160cb36ffe4827c32ee8e
    resource: repo://oms-core/src/main/java/org/omslab/core/service/OutboxNudge.java
  - id: openwiki-source-5cbdde2f2b3ec65d16451e78
    resource: repo://oms-core/src/main/java/org/omslab/core/service/OutboxPayloads.java
  - id: openwiki-source-80fda66a33b920d5784a6ec2
    resource: repo://oms-core/src/main/java/org/omslab/core/service/OutboxRelay.java
  - id: openwiki-source-7491ff40e9cec6cfb8f9ba1d
    resource: repo://oms-core/src/main/java/org/omslab/core/service/OutboxTraceContext.java
  - id: openwiki-source-d39741f92723b09cca47f09a
    resource: repo://oms-core/src/main/resources/application.yml
  - id: openwiki-source-61ab229ae332db0297618f02
    resource: repo://oms-core/src/main/resources/db/changelog/021-outbox-correlation-id.yaml
generated: { by: "claude-code", at: "2026-12-28T18:47:55.067Z" }
verified:
  - by: openwiki/0.11.0
    at: 2026-12-30T17:27:07.520Z
---

# Transactional Outbox and Kafka Publishing

oms-core never sends to Kafka from the command path. Every state change writes an **`outbox` row in
the same transaction** as the change. `OutboxRelay` publishes those rows afterwards. That gives two
guarantees:

- A rolled-back command publishes nothing.
- A committed change is eventually published, in per-order order.

The broker stays off the request path: a Kafka outage delays publication but never fails a command.

```mermaid
sequenceDiagram
  participant P as Processor (command tx)
  participant DB as PostgreSQL
  participant R as OutboxRelay (OUTBOX_RELAY leader)
  participant MP as MessagePublisher
  participant K as Kafka
  participant DLT as <topic>.oms-core.DLT

  P->>DB: one tx: orders, order_events, outbox pointer rows (with traceparent)
  P-->>R: after commit: OutboxNudge.nudge() (or 200 ms poll)
  R->>DB: claimPending: SELECT ... FOR UPDATE, ordered, held aggregates skipped
  DB-->>R: batch grouped by aggregate (topic + root order id)
  loop per aggregate, on its own virtual thread
    R->>DB: OutboxPayloads: the batch's order_events snapshots and executions
    R->>MP: publish(row)
    MP->>K: send(topic, key = root order id, Avro record)
    alt acknowledged
      K-->>R: ack
      R->>DB: delete the batch's acknowledged rows, one statement
    else broker or registry unreachable
      R->>R: leave row, no attempt counted
    else retryable failure
      R->>DB: attempts++, next_attempt_at = now + back-off
    else not retryable, or window / max attempts used up
      R->>DLT: OutboxDeadLetterPublisher
      R->>DB: park row (parked_at, dead_letter_topic), aggregate held
    end
  end
```

The row is deleted only after the broker acknowledged it, and a failed row holds the rest of its
aggregate back, so one order tree's records are never published out of order.

## Topics and keys

| Topic (property) | Record | Staged by |
|---|---|---|
| `oms_orders` (`kafka.order-topic`) | `OrderMessage`: the order after each change | every `OrderEventAppender` append |
| `oms_executions` (`kafka.execution-topic`) | `Execution`: the fill as the venue reported it; for a bust or correction, the reversed execution with ExecType H or G and `execRefId` | `appendExecutionEvent`, `recordExecutionLifecycle` |
| `oms_order_executions` (`kafka.order-execution-topic`) | `OrderExecution`: one record per fill or reversal, with the order it changed | the order-execution projection (`ProjectTask`), for fills and reversals alike |
| `commands` (`kafka.command-topic`) | inbound only | — |

The **Kafka key** of every record for an order is its **root order id**
(`OrderEventAppender.partitionKey`). A standalone order is its own root, so its key is its order id;
a market order placed from a client order is keyed by the client's id (see
[Order Trees](order-trees.md)). All records of one order tree therefore land on one partition of each
topic and are consumed in commit order.

## Staging

`OrderEventAppender` is the only writer of outbox rows. See
[Event Log, Versioning and Replay](event-log-and-versioning.md). A row has:

- `aggregate_type`: `ORDER`, `EXECUTION`, `PROJECTION`, or the legacy `ORDER_EXECUTION`.
- `aggregate_id`: the Kafka key.
- `topic`, `order_id`, `aggregate_version` (the event version), and `exec_id` for executions.
- `correlation_id`: the command's correlation id, or the root order id when it has none, for the
  relay's publish span (changelog 021, SPEC-0082, SPEC-0145).
- `trace_parent`: the W3C `traceparent` of the command's span, so that the publish joins the command's
  trace (changelog 034, SPEC-0148).
- Bookkeeping: `attempts`, `next_attempt_at`, `parked_at` and `dead_letter_topic`.

**Pointer rows (SPEC-0047).** `ORDER` and `EXECUTION` rows carry **no payload**. When publishing,
`OutboxPayloads` builds the record from what the change already stored:

- The order snapshot in `order_events`, looked up by `(order_id, version)`.
- The execution in `executions`, looked up by `(order_id, exec_id)`.

The order is serialized once per change instead of three times. `OutboxPayloads` reads the targets of a
whole batch in at most one query for the events and one for the executions (SPEC-0142). A missing target is a definitive
failure, never a race, because the target committed in the same transaction as the row. `PROJECTION`
rows, and rows staged before SPEC-0047, carry an Avro payload, its schema full name and a writer
schema id.

## The relay

`OutboxRelay` exists only when `kafka.enabled=true`.

### When it drains

- **Nudge.** `OutboxNudge.afterCommit()` registers one after-commit hook per transaction that staged
  rows, and calls `relay.nudge()`. Nudges coalesce on a single-threaded executor, so one drain covers
  any number of them. Nothing happens on rollback.
- **Poll.** `@Scheduled(fixedDelay = kafka.outbox.poll-interval-ms)`, default 200 ms. This is the
  fallback for commits on other instances, crashes between commit and nudge, and rows waiting out a
  back-off.
- A drain keeps going while batches come back full (`kafka.outbox.batch-size`, 500) and still publish
  something.

### Single drainer

Ordering holds because exactly one relay drains (SPEC-0048):

- Only the instance holding the `OUTBOX_RELAY` leadership role drains. See
  [Persistence, Partitioning and Archiving](persistence-and-archiving.md).
- Leadership is re-checked **before every batch**.
- Within an instance, drains are serialized by a lock. A drain requested while one is running sets a
  flag, and the running drain loops once more.
- On shutdown the relay is a `SmartLifecycle` with a higher phase than `Leadership`. It stops
  draining and waits up to `drain-timeout-ms` for in-flight sends **before** the leadership lock is
  released, so a successor never overlaps it.

### Claiming

`OutboxRepository.claimPending` is a `PESSIMISTIC_WRITE` (`SELECT … FOR UPDATE`) query ordered by
`id`. It:

- **Waits** for rows another transaction holds rather than skipping them. During a leader handover,
  skipping would let the new leader publish an aggregate's later rows first.
- **Holds an aggregate** (topic + key) when any of its rows is parked, or is waiting out its back-off
  (`next_attempt_at` in the future). Its later rows wait behind it.
- Publishes one order's rows in **version order** even when pooled ids are out of order. If an
  inversion exists, only the order's lowest pending version is claimable until it clears.

### Sending

The claimed batch is grouped by aggregate:

- Aggregates are independent. Each aggregate's chain runs on its own **virtual thread**, so one slow
  or failing order does not delay the others (SPEC-0026).
- Within an aggregate, a row is sent only after the previous one was **acknowledged**. The first
  failure stops that aggregate for the rest of the drain.
- An aggregate with a send still unsettled from an earlier drain is skipped, so a resend can never
  overtake it.
- `MessagePublisher` sends with `KafkaTemplate.send(topic, aggregateId, record)`. The producer runs
  with `acks=all`, idempotence on, `max.in.flight=5` and `max.block.ms=10s`.

The drain waits up to `kafka.outbox.drain-timeout-ms` (30 s). Then, in the claiming transaction:

| Row outcome | Effect |
|---|---|
| Acknowledged | Row **deleted**, with all acknowledged rows of the batch in one statement (SPEC-0142) |
| Not settled in time, or never sent | Untouched. No attempt is counted. Sent again next drain, in order |
| Broker or registry unreachable (Kafka `RetriableException` or I/O anywhere in the chain) | No attempt counted. Retried every drain, so an outage only delays |
| Not retryable (`ErrorClassifier`) | Dead-lettered at once |
| Other failure | `attempts++`, `next_attempt_at = now + back-off` (error policy). Dead-lettered once `retry-for` has passed or `kafka.outbox.max-attempts` (50) is reached |

### Dead-lettering and parking

`OutboxDeadLetterPublisher` writes the message to `<topic>.oms-core.DLT`. See
[Kafka Error Policy and Dead Letters](../integrations/kafka-error-policy-and-dead-letters.md).

A dead-lettered row is **not deleted**. It is **parked** (`parked_at`, `dead_letter_topic`), and the
rest of its aggregate stays held behind it, so nothing is published out of order. A row whose DLT
refused it is parked too. If the broker is unreachable even for the DLT, the row simply waits.

Parked rows need an operator. The read-only admin API under `/api/query/admin/outbox/*` lists them, and
`RedriveController` un-parks one (SPEC-0099): its retry state is reset and the relay claims it again,
followed by the rows held behind it.

## Metrics

| Metric | Meaning |
|---|---|
| `oms.outbox.pending` | Rows in the outbox |
| `oms.outbox.stuck` | Parked rows needing attention |
| `oms.outbox.oldest.age` (s) | Age of the oldest unparked row, i.e. publication lag |
| `oms.outbox.drains` | Batches claimed by this instance. Stays 0 on a follower |
| `oms.outbox.dwell` | Time from a row's creation to the broker's acknowledgement, per topic (SPEC-0139) |

The relay also ends `oms_processing_time` for an order that is not a client order, when it publishes the
order's creation.

## Tracing a publish

The relay runs after the command has committed, on another thread. The row's `trace_parent` carries the
command's trace across that gap: `OutboxTraceContext` makes it current again for the send, so every send
of a row, a retry or a redrive too, is in the command's trace and takes its sampling decision
(SPEC-0148). A row without one is published in a trace of its own. `MessagePublisher` wraps each send in
an `oms.outbox.publish` observation (SPEC-0082):

- a span named `outbox publish <topic>`, with the template's producer span inside it, ending when the
  broker answers; a rejected send is recorded as the span's error;
- high-cardinality span attributes `oms.order_id`, `oms.correlation_id` and `oms.aggregate_id` from
  the row, so a TraceQL search on `span.oms.correlation_id` finds the publish trace next to the
  command's own;
- a timer `oms.outbox.publish` tagged only `topic` and `oms.aggregate_type`.

See [Observability](../operations/observability.md).

## Topic provisioning

`KafkaTopicProvisioner` creates oms-core's four topics when they are missing, with
`kafka.topics.partitions` (6) and `replication-factor` (1). It also reports the command topic's real
partition count, which becomes the command listener's concurrency. It **never resizes** an existing
topic, because adding partitions moves keys and would break per-order ordering. It only warns, and
resizing is a manual operator step: drain, resize, restart. That is why it does not use Spring's
`NewTopic` beans: `KafkaAdmin` would raise the partition count.

## Running without Kafka

With `KAFKA_ENABLED=false`, the default for host-native runs, there is no relay, listener or
decoder. Commands still commit, events are recorded and outbox rows accumulate. They are published
once a relay runs against the same database.

## Tests

In `oms-core/src/test/java/org/omslab/core/integration`:

- `PointerOutboxIntegrationTest`, `OutboxClaimIntegrationTest`, `OutboxBatchIntegrationTest`.
- `OutboxHoldIntegrationTest`, `OutboxHoldTwoInstanceIntegrationTest`.
- `OutboxNudgeIntegrationTest`.
- `OutboxDeadLetterIntegrationTest`, `OutboxInspectorIntegrationTest`, `OutboxRedriveIntegrationTest`.
- `OutboxTraceIntegrationTest`.
- `KafkaTopicProvisionerIntegrationTest`, `OrderExecutionPublicationIntegrationTest`.

The unit test `model/OutboxMessageRetryWindowTest` covers the retry window.
