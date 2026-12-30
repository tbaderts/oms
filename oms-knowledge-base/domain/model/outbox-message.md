---
aliases: [domain/outbox-message]
type: Domain Concept
title: "Outbox Message"
description: "The outbox row that announces a change on Kafka: staged in the transaction of the change, usually as a pointer to the stored event, published and deleted by the relay; its fields, states, redrive, and the measured relay throughput behind the default batch size."
tags: [outbox, kafka, entity, relay, throughput, batch-size]
status: stable
updated: "2026-12-28T23:12:34Z"
entity: "OutboxMessage"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/model/OutboxMessage.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OutboxRelay.java"
  - resource: "repo:oms-core/src/main/resources/db/changelog/003-event-sourcing-and-outbox.yaml"
  - resource: "repo:oms-core/src/main/resources/db/changelog/020-outbox-dead-letter.yaml"
  - resource: "repo:oms-core/src/main/resources/db/changelog/021-outbox-correlation-id.yaml"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/OutboxRelayTest.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OutboxPayloads.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/admin/OutboxRedriveService.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/load/RelayThroughputRecordTest.java"
relations:
  specifies: [/capabilities/event-publication.md, /capabilities/failure-recovery.md]
  decidedBy: [ADR-005]
---
# Outbox Message

An outbox message is a Kafka message that has not been sent yet. It is written in the same database
transaction as the change it announces, so the database and Kafka cannot disagree: either both the
change and the message exist, or neither does.

## Structure

| Field | Meaning |
|---|---|
| `id` | Primary key, from `outbox_seq` one at a time. The relay publishes the rows of one topic and key in id order |
| `aggregateType` | `ORDER`, `EXECUTION` or `PROJECTION`; selects the message. `ORDER_EXECUTION` exists only for old rows |
| `aggregateId` | The Kafka key: the root order id of the tree |
| `aggregateVersion` | The event version that produced the message (`eventId` or `orderVersion` in the message) |
| `orderId`, `execId` | The order and, for `EXECUTION`, the execution the message is about |
| `topic` | Target topic |
| `payloadType`, `payload` | For `PROJECTION` rows: the schema's full name and the Avro binary |
| `payloadSchemaId` | For `PROJECTION` rows: the registry id of the schema the payload was written with. While it is null, the payload is read with the current class's schema |
| `orderPayload`, `executionPayload` | Empty; only rows from before pointers have them |
| `correlationId` | The command's correlation id, or the root order id without one; put on the relay's span. Null on `PROJECTION` rows |
| `traceParent` | The W3C trace context of the staging span; the message is published in that trace ([Logging and Tracing](../../architecture/patterns/logging-and-tracing.md#crossing-service-boundaries)) |
| `createdAt`, `attempts`, `lastError` | Age and retry bookkeeping |
| `firstFailedAt`, `nextAttemptAt` | Start of the retry window, and when the row may be tried again |
| `parkedAt`, `deadLetterTopic` | Set when the row is given up. `deadLetterTopic` is null if the dead-letter topic refused the message too |

## Pointers instead of payloads

`ORDER` and `EXECUTION` rows carry no message. They point at stored data, and the relay builds the message when
it publishes (`OutboxPayloads`): the order from `order_events` by order and version, the execution from
`executions` by order and `execId`. So an order's snapshot is stored once per change. A `PROJECTION`
row carries its payload: the message of a [projection](../../architecture/concepts/projections.md), or the
`Execution` record of an execution that was busted, whacked or corrected, whose stored row keeps the venue's values.

- **A missing target is a defect and not a race**, because it is committed together with the row. The message is
  retried for the retry window, then dead-lettered.
- **An unreadable event or execution fails only its own messages**, not the batch.

## States of a row

The state is derived from the row and never stored.

| State | Meaning |
|---|---|
| pending | will be sent, now or after its back-off |
| stuck | parked: dead-lettered, or refused by its dead-letter topic |
| held | behind a stuck row of the same topic and key |

A published row is deleted. The **Outbox** tab of the [Admin UI](../../ui/admin-ui.md) shows the waiting rows
through the [Query API](../interfaces/query-api.md#operations-outbox-and-dead-letters). Its *pending* count
leaves out stuck and held rows; the gauge `oms.outbox.pending` counts all three.

When a row is retried or parked:
[Failures of the outbox relay](../../architecture/patterns/kafka-messaging.md#failures-of-the-outbox-relay).

## Redrive of a stuck row

An operator with the role `oms-ops` can make a stuck row pending again
(`POST /api/command/admin/outbox/messages/{id}/redrive`). It resets `attempts` and clears `parkedAt`,
`firstFailedAt`, `nextAttemptAt` and `deadLetterTopic`; `lastError` stays until the message is published. The
relay then sends it and the rows held behind it, or parks it again. The old dead-letter topic and park time
remain in the `[redrive]` log line and the redrive's [command log](command-log.md#redrive-rows) row. No operator
action deletes a message.

## Batch size and relay throughput

The relay publishes up to `OUTBOX_BATCH_SIZE` rows in one transaction, 500 by default. It reads all their
snapshots in one query and their executions in another, and deletes the sent rows in one statement.

**Why 500:** it was the fastest of the three sizes measured. Each figure is the median rate of five drains of
20,900 messages (1,900 orders with an accept and three fills each):

| Relay | Batch size | Messages per second |
|---|---|---|
| Reading and deleting row by row (before SPEC-0142) | 100 | 311 and 527 (two runs) |
| Reading and deleting in batches | 100 | 1,144 and 1,173 (two runs) |
| Reading and deleting in batches | 250 | 2,676 |
| Reading and deleting in batches | 500 | 3,507 |

- Measured on 2026-12-24 on a shared Linux developer machine with 4 processors. It compares the settings and
  is not a capacity figure. Sizes above 500 were not measured.
- **When to lower it:** a batch ends with its slowest key, so one busy order tree can delay the next batch, and
  the rows stay locked until the broker has acknowledged them (at most 30 s).
- `OutboxRelayThroughputRunnerTest` measures; the reports are in
  `oms-core/src/test/resources/relay-throughput-2026-12/`. `RelayThroughputRecordTest` fails if the default is not
  the fastest recorded size.

## Related

- [Event Publication](../../capabilities/event-publication.md): how the relay claims and sends.
- [Message API](../interfaces/message-api.md): the messages.
- Decision: [Transactional Outbox](../../architecture/decisions/ADR-005-transactional-outbox.md).
