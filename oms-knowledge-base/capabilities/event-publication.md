---
type: Capability
title: "Event Publication"
description: "Getting every order and execution change onto Kafka reliably and in order, for downstream systems, through the transactional outbox."
tags: [kafka, outbox, events, publication, ordering, at-least-once]
status: stable
updated: "2026-12-30T21:07:49Z"
maturity: "implemented"
commands: []
features: ["job:OutboxRelay"]
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OutboxRelay.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/MessagePublisher.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OutboxDeadLetterPublisher.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/repository/OutboxRepository.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/OutboxRelayTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/EventSourcingIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OutboxDeadLetterIntegrationTest.java"
---
# Event Publication

Other systems learn about every order change from Kafka. A command stores its messages in the database
together with the change, and the outbox relay publishes them. So no message is lost, and none tells of a
change that was rolled back.

## What is published

| Topic | Content |
|---|---|
| `oms_orders` | the order after each change |
| `oms_executions` | each fill, bust and correction |
| `oms_order_executions` | each of these with the order as it was after it, for booking |

All messages of an order tree have the same key, the root order, so they stay in order on one partition.

## How the outbox relay publishes

- **When.** The relay is woken after each commit on its instance, and it also polls every 200 ms. It takes up
  to 500 messages at a time (`OUTBOX_BATCH_SIZE`).
- **Order.** Within one topic and key, a message is sent only after the broker acknowledged the one before.
  Different keys go out in parallel.
- **Failures.** A message that fails holds only the later ones of its key. One that keeps failing is
  dead-lettered and parked until an operator redrives it
  ([Failure Inspection and Recovery](failure-recovery.md)).
- **Outages.** While Kafka is down, commands go on and the messages wait.
- **At least once.** A message can arrive twice. Consumers recognise it by its keys.
- **Several instances.** One of them leads and publishes; if it stops, another takes over.

## How to see that publication lags

`oms.outbox.pending` counts all messages in the outbox, parked ones included, and
`oms.outbox.stuck` counts the parked ones. `oms.outbox.oldest.age` says how long the oldest message that is not
parked has waited. `oms.outbox.dwell` measures the time a message spends in the outbox.

## Actors and use cases of event publication

- [UC-009 Receive order and execution events downstream](use-cases/UC-009-consume-events.md): [Downstream System](actors/downstream-system.md)

## Requirements of event publication

- [FR-023 Publish staged messages in commit order](functional-requirements/FR-023-relay-outbox-in-order.md)
- [FR-024 Retry failed publication](functional-requirements/FR-024-retry-failed-publication.md)
- [NFR-004 Reliable, ordered event publication](non-functional-requirements/NFR-004-reliable-publication.md)
- [NFR-010 Backward-compatible contracts](non-functional-requirements/NFR-010-contract-compatibility.md)
- [NFR-011 Run several oms-core instances safely](non-functional-requirements/NFR-011-several-instances.md)

## Interfaces and details of event publication

- [Message API](../domain/interfaces/message-api.md)
- [Outbox Message](../domain/model/outbox-message.md): the table and the states of a row
- [Kafka Messaging: failures of the outbox relay](../architecture/patterns/kafka-messaging.md#failures-of-the-outbox-relay): the retry window and outages
- [Messages with their own payload](../domain/model/outbox-message.md#messages-with-their-own-payload): where `oms_order_executions` comes from
- [Streaming Service](../architecture/context/streaming-service.md): a consumer of the topics
- [Transactional Outbox decision](../architecture/decisions/ADR-005-transactional-outbox.md)
- [Observability](../infrastructure/observability.md): metrics, alerts and runbooks

## Known gaps of event publication

- When the 500 oldest messages all belong to keys whose last send the broker has not answered yet, newer keys
  wait too. Keys that are parked or wait for a retry do not count.
- Messages cannot be published again from the event log (TD-23, [FR-102](functional-requirements/FR-102-republish-events-from-the-event-log.md)).
- A message that can never be sent cannot be discarded by an operator.
