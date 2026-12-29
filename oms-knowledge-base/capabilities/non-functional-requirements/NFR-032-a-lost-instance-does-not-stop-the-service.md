---
type: Requirement
title: "A lost instance does not stop the service"
description: "When one instance of a service stops, another goes on with its work, and no accepted command or committed event is lost."
tags: [non-functional, availability, failover, restart, instances]
status: stable
updated: "2026-12-28T23:20:44Z"
id: "NFR-032"
priority: "must"
implementation: "partial"
capability: "/capabilities/failure-recovery.md"
category: "availability"
metric: "Time without service after one instance is lost; commands and events lost"
target: "0 lost; no target agreed for the time"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:13:38Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OutboxRelay.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/TwoInstanceIntegrationTest.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/omslab/streaming/kafka/KafkaReadingHealthIndicator.java"
  - resource: "repo:docker-compose.yml"
---
# NFR-032 A lost instance does not stop the service

When one instance of a service stops, another goes on with its work, and no accepted command or committed event is lost.

| Category | Metric | Target |
|---|---|---|
| availability | Time without service after one instance is lost; commands and events lost | 0 lost; no target agreed for the time |

## How it is met

- **State is in PostgreSQL and Kafka, not in an instance.** Two instances of oms-core can run on one
  database. The relay is one role and the scheduled jobs are another; an instance leads a role through an
  [advisory lock](../../architecture/patterns/transaction-handling.md#leader-election-with-advisory-locks), and another
  takes over when the leader is gone.
- **Committed events wait in the outbox** until a relay publishes them ([NFR-004](NFR-004-reliable-publication.md)).
- **Several streaming instances** each read every event, and an instance reports ready only when it reads both topics
  ([NFR-018](NFR-018-no-stream-event-is-lost-with-several-instances.md)).

## How it is verified

`TwoInstanceIntegrationTest` runs two instances of oms-core on one database and broker;
`exactlyOneRelayLeaderAndTakeover` stops the relay's leader cleanly. No test kills an instance.

## Known gaps

- No availability target is agreed, and the time of a takeover is not measured under load.
- The compose stack runs one PostgreSQL primary and one Kafka broker. Without the primary no command is applied.
  Without the broker, commands over Kafka and the venue's answers stop; REST commands go on, and their events wait in
  the outbox. [NFR-029](NFR-029-backup-and-disaster-recovery.md) covers the loss of the data.
- By default the compose stack runs one instance of each service. The profile `two-instances` adds a second oms-core on
  port 8095, but the UI and the streaming service call the first one only.
- An update without downtime, one instance after the other, is not tested.

Capability: [Failure Handling and Recovery](../failure-recovery.md).
