---
type: Requirement
title: "No stream event is lost with several instances"
description: "With several streaming instances, each subscriber of a running instance gets every event of its orders in order."
tags: [non-functional, availability, streaming, scalability]
status: stable
updated: "2026-12-28T22:47:40Z"
id: "NFR-018"
priority: "must"
implementation: "implemented"
capability: "/capabilities/real-time-streaming.md"
category: "availability"
metric: "Events missed by a subscriber of a running instance"
target: "0"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T22:47:40Z" }
sources:
  - resource: "repo:oms-streaming-service/src/main/java/org/omslab/streaming/service/KafkaEventStreamProvider.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/omslab/streaming/kafka/LivePositions.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/omslab/streaming/kafka/KafkaReadingHealthIndicator.java"
  - resource: "repo:oms-streaming-service/src/test/java/org/omslab/streaming/kafka/TwoInstancesIntegrationTest.java"
---
# NFR-018 No stream event is lost with several instances

With several streaming instances, each subscriber of a running instance gets every event of its orders in order.

| Category | Metric | Target |
|---|---|---|
| availability | Events missed by a subscriber of a running instance | 0 |

## How it is met

- Every instance reads both topics completely, in a consumer group of its own. A second instance takes no events away.
- Each instance keeps its reading positions in the process, so it goes on where it was after Kafka has been away.
- An instance is not ready until it reads both topics (`KafkaReadingHealthIndicator`). Until then it refuses
  subscriptions.

## How it is verified

`TwoInstancesIntegrationTest`, with two full instances on one broker:
- both subscribers get every event in order;
- an instance that starts and stops costs the other nothing;
- events published while Kafka was away arrive afterwards.

## Known gaps

- A subscriber of the instance that stops loses its stream. It must subscribe again and load a new snapshot.
- An event that cannot be decoded is dead-lettered, not sent.

Capability: [Real-time Streaming](../real-time-streaming.md).
