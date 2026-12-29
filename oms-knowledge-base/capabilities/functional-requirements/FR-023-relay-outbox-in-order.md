---
aliases: [functional-requirements/FR-023-relay-outbox-in-order]
type: Requirement
title: "Publish staged messages in commit order"
description: "Order and execution changes reach Kafka in the order they were committed, for each order tree, and leave the outbox once acknowledged."
tags: [functional, event-publication, outbox, kafka, ordering]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-023"
priority: "must"
implementation: "implemented"
capability: "/capabilities/event-publication.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OutboxRelay.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/repository/OutboxRepository.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/OutboxRelayTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/EventSourcingIntegrationTest.java"
---
# Publish staged messages in commit order

A commit that staged messages wakes the outbox relay at once. The relay also polls every 200 ms
(`kafka.outbox.poll-interval-ms`), for commits of other instances and for retries.

- **Within an aggregate** (one topic and key, so one partition), messages are sent in id order, each
  only after the broker acknowledged the one before.
- **Different aggregates** are in flight together, with no order between them.

Capability: [event-publication](../event-publication.md).
