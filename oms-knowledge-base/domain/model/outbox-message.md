---
aliases: [domain/outbox-message]
type: Domain Concept
title: "Outbox Message"
description: "A message staged in the outbox table in the same transaction as a state change, later published to Kafka by the outbox relay."
tags: [outbox, kafka, entity]
status: draft
updated: "2026-12-25T15:04:00Z"
entity: "OutboxMessage"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/example/oms/model/OutboxMessage.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/OutboxRelay.java"
  - resource: "repo:oms-core/src/main/resources/db/changelog/003-event-sourcing-and-outbox.yaml"
  - resource: "repo:oms-core/src/main/resources/db/changelog/020-outbox-dead-letter.yaml"
  - resource: "repo:oms-core/src/main/resources/db/changelog/021-outbox-correlation-id.yaml"
  - resource: "repo:oms-core/src/test/java/org/example/oms/service/OutboxRelayTest.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/admin/OutboxRedriveService.java"
---
# Outbox Message

An outbox message is a Kafka message that has not been sent yet. It is written in the same database
transaction as the change it announces, so the database and Kafka cannot disagree: either both the
change and the message exist, or neither does.

## Structure

| Field | Meaning |
|---|---|
| `id` | Primary key, from `outbox_seq` one at a time. The relay publishes each aggregate's rows (same `topic` and `aggregateId`) in id order, which preserves per-order ordering: the rows are staged under the order's row lock, and exactly one instance, the relay leader, drains them (SPEC-0048). As a safety net, one order's rows are never published out of version order: if an order's pending rows on a topic have a lower version at a higher id, only its lowest version is claimed until that clears (SPEC-0047) |
| `aggregateType` | `ORDER`, `EXECUTION`, `PROJECTION` (a message staged by a [projection](../../architecture/concepts/projections.md), SPEC-0020), or `ORDER_EXECUTION` (rows staged before SPEC-0020); selects the message and the payload columns read |
| `aggregateId` | The Kafka key: the order's `rootOrderId`, or its own `orderId` when it has none |
| `aggregateVersion` | The event-log version that produced the message (`eventId` / `orderVersion` on the wire); equal to the order's `txNr` at staging (SPEC-0027) |
| `orderId`, `execId` | The order the message is about and, for `EXECUTION`, the execution (SPEC-0047). `ORDER` and `EXECUTION` rows are **pointers**: the relay reads the record back at publish time, the order from `order_events` by `(order_id, version)` and the execution from `executions` by `(order_id, execid)`. Null on rows staged before SPEC-0047 |
| `correlationId` | The correlation id of the command that staged an `ORDER` or `EXECUTION` row (changelog 021, SPEC-0082). The relay's `outbox publish <topic>` span carries it as `oms.correlation_id`, so one business flow can be found across the outbox in Tempo. Not part of any payload. The root order id when the command had none (SPEC-0145). Null on `PROJECTION` rows, and on rows staged before SPEC-0082 |
| `traceParent` (`trace_parent`) | The W3C `traceparent` of the span that staged the row (changelog 034, SPEC-0148). The relay publishes the row in that trace, with its sampling decision ([Logging and Tracing](../../architecture/patterns/logging-and-tracing.md#crossing-service-boundaries)). Null when the command ran in no trace, and on rows staged before SPEC-0148. A value that cannot be read is ignored |
| `topic` | Target topic (`oms_orders`, `oms_executions` or `oms_order_executions`) |
| `orderPayload`, `executionPayload` | Only on rows staged before SPEC-0047 (`EXECUTION` and `ORDER_EXECUTION` rows carry both), which still publish from them. Rows staged since are pointers and leave both empty, so a fill serializes the order once, in `order_events` |
| `payloadType`, `payload` | For `PROJECTION` rows: the Avro record's schema full name and its binary encoding |
| `createdAt`, `attempts`, `lastError` | Bookkeeping for retries. `createdAt` of the oldest pending message feeds `oms.outbox.oldest.age` |
| `firstFailedAt`, `nextAttemptAt` | When the message first failed retryably, which starts the `kafka.error-policy.retry-for` window, and when it may be tried again; the relay does not claim it, or its aggregate's later rows, before then (SPEC-0077) |
| `parkedAt`, `deadLetterTopic` | Set when the message is dead-lettered (to `deadLetterTopic`, `<topic>.oms-core.DLT`) or its dead-letter topic refused it (`deadLetterTopic` null). A parked message is no longer retried and stays in the table for investigation; the later messages of its aggregate stay too, held behind it (SPEC-0026, SPEC-0077). Changelog 020 parked the rows that had reached the old limit of 10 attempts |

The relay handles a batch of up to `OUTBOX_BATCH_SIZE` rows (default 500, the fastest size in the
[Relay Throughput](../../architecture/assessments/relay-throughput-2026-12.md) measurement) in one
transaction. It reads the snapshots of all pointers in one query and their executions in another, and
deletes the acknowledged rows in one statement (SPEC-0142). A stored event or execution that cannot be read, for instance one with a value only a
newer build knows, fails only the messages that point at it: if the batch's executions cannot be read
together, the relay reads them one by one.

The index `idx_outbox_topic_aggregate_id` (changelog 009) serves the relay's check for a held
aggregate, and `idx_outbox_order_version` (changelog 015) its per-order version check.

A pointer whose event or execution does not exist fails definitively: `lastError` names the order
and the version. It is retried for the `retry-for` window, then dead-lettered and parked, and its
aggregate is held like any stuck row. The target is committed in the same transaction as the row, so a missing one is a
defect, not a race. How the relay claims, sends and retries: [Event Publication](../../capabilities/event-publication.md#the-relay-spec-0026).

**Seeing the outbox (SPEC-0075).** oms-ui's **Outbox** tab shows the messages waiting, by state:
- *pending:* retried as usual;
- *stuck:* parked (dead-lettered, or refused by its dead-letter topic);
- *held:* behind a stuck message of the same topic and key.

A message waiting out its back-off is *pending*.

It shows each one's attempts and `lastError`, and its payload or pointer target. The state is
derived on every read with the relay's own predicates, never stored. It is served by
`GET /api/query/admin/outbox/*` ([Query API](../interfaces/query-api.md#operations-outbox-and-dead-letters)).
Its *pending* count excludes stuck and held messages. The `oms.outbox.pending` gauge counts
every row in the outbox, all three states, so Grafana and the tab differ whenever a message is
stuck.

**Redrive: stuck → pending (SPEC-0099).** An operator redrives a stuck message
(`POST /api/command/admin/outbox/messages/{id}/redrive`, role `oms-ops`, or **Redrive** in its
detail in the Outbox tab). One conditional update, only if the row is parked, sets `attempts` to 0
and clears `parkedAt`, `firstFailedAt`, `nextAttemptAt` and `deadLetterTopic`; `lastError` is kept
until the message is published. The row is then pending again, and the relay publishes it and the
messages held behind it, or parks it again if the cause persists. The previous dead-letter topic and
park time are kept only in the `[redrive]` audit log line and the redrive's [command log](command-log.md#redrive-rows) row. A message is never deleted by an
operator action.

## Related

- [Event Publication](../../capabilities/event-publication.md)
- Decision: [Transactional Outbox](../../architecture/decisions/ADR-005-transactional-outbox.md)
- [Kafka Topics](../interfaces/message-api.md)
