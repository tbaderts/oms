---
type: Use Case
title: "Receive order and execution events downstream"
description: "A downstream system receives every order and execution change from Kafka, in order for each order tree."
tags: [use-case, kafka, consumer, events]
status: stable
updated: "2026-12-28T23:09:41Z"
id: "UC-009"
actors: [/capabilities/actors/downstream-system.md]
capability: "/capabilities/event-publication.md"
---
# UC-009 Receive order and execution events downstream

A downstream system receives every order and execution change from Kafka, in order for each order tree.

Capability: [event-publication](../event-publication.md). Actors: [Downstream System](../actors/downstream-system.md).

## Preconditions

- The consumer reads the topics with the published schemas.

## Main Flow

1. A command commits; its messages are stored in the outbox in the same transaction.
2. The relay publishes them in the order they were committed, keyed by the root order.
3. The consumer processes each record and recognises repeats by the keys in the record.

## Alternative Flows

- Kafka is unavailable: commands still commit, and the messages follow later.
- A message cannot be published: only the later messages of its topic and order tree wait, until an operator redrives it (UC-024).

## Postconditions

- The consumer has received every change at least once, in order for each order tree.

## Requirements

- [FR-023 Publish staged messages in commit order](../functional-requirements/FR-023-relay-outbox-in-order.md)
- [FR-024 Retry failed publication](../functional-requirements/FR-024-retry-failed-publication.md)
- [NFR-004 Reliable, ordered event publication](../non-functional-requirements/NFR-004-reliable-publication.md)
- [NFR-010 Backward-compatible contracts](../non-functional-requirements/NFR-010-contract-compatibility.md)
- [NFR-011 Run several oms-core instances safely](../non-functional-requirements/NFR-011-several-instances.md)
