---
aliases: [architecture/transactional-outbox]
type: Decision
id: "ADR-005"
title: "Decision: Transactional Outbox"
description: "Kafka messages are staged in the database in the transaction of the change and published by one relay; dead letters and redrives are the only direct writes to Kafka."
tags: [decision, outbox, kafka]
status: stable
updated: "2026-12-28T23:14:22Z"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OutboxRelay.java"
  - resource: "repo:specs/policies/architecture-policies.md"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/architecture/KafkaOutboxArchitectureTest.java"
---
# Decision: Transactional Outbox

## Context: why not publish to Kafka directly
Publishing to Kafka from the command path lets the database and Kafka disagree after a failure.

## Decision
Stage messages in the table `outbox` in the command's transaction. Only `OutboxRelay` publishes them
(policy P-06).

Two writers reach Kafka directly, because neither publishes a change of an order:
- the dead-letter publishers of the Kafka error policy, among them `OutboxDeadLetterPublisher`;
- `CommandRedriveSender`, which puts a dead-lettered command back on the topic `commands`.

`ArchitectureRules` holds the list of classes that may use a producer; `KafkaOutboxArchitectureTest` checks it.

## Consequences
- At-least-once delivery, ordered per order; consumers must be idempotent.
- Kafka outages delay publication but do not fail commands.
- A message that cannot be published delays only its own aggregate (topic and key): the relay
  sends different aggregates in parallel and holds the later messages of a failing one behind it.
  A message that exhausted its attempts holds its aggregate until an operator acts.
- Ordering rests on one relay leader per database and, as a safety net, on the relay
  never claiming one order's rows out of version order.
- `ORDER` and `EXECUTION` rows are pointers: the relay reads the order's snapshot
  from `order_events` and the execution from `executions` at publish time, on its drain thread.
  The fill's write set is one copy of the order instead of three, at the cost of one indexed read
  per row when publishing.

Capability: [Event Publication](../../capabilities/event-publication.md).

Context: [C4 Model](../context/c4-model.md).
