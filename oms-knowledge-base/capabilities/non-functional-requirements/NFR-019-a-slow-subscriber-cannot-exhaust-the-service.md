---
type: Requirement
title: "A slow subscriber cannot exhaust the service"
description: "The events waiting for one stream subscriber are limited; at the limit its stream ends with an error."
tags: [non-functional, reliability, streaming, backpressure]
status: stable
updated: "2026-12-28T23:31:22Z"
id: "NFR-019"
priority: "must"
implementation: "implemented"
capability: "/capabilities/real-time-streaming.md"
category: "reliability"
metric: "Events waiting per subscriber"
target: "At most 10,000 (configured default)"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T22:47:40Z" }
sources:
  - resource: "repo:oms-streaming-service/src/main/java/org/omslab/streaming/service/KafkaEventStreamProvider.java"
  - resource: "repo:oms-streaming-service/src/main/resources/application.yml"
  - resource: "repo:oms-streaming-service/src/test/java/org/omslab/streaming/service/KafkaEventStreamProviderTest.java"
---
# NFR-019 A slow subscriber cannot exhaust the service

The events waiting for one stream subscriber are limited; at the limit its stream ends with an error.

| Category | Metric | Target |
|---|---|---|
| reliability | Events waiting per subscriber | At most 10,000 (configured default) |

## How it is met

`KafkaEventStreamProvider` buffers live events per subscriber, also while the snapshot is read. The limit is
`streaming.subscriber.max-pending` (`SUBSCRIBER_MAX_PENDING`). When it is reached, that stream ends with an error and
`oms.streaming.subscriber.overflow` counts it. The client subscribes again with a snapshot.

With a filter, only the newest change of each row is held while the snapshot is read: at most `max-pending` rows that
match, and at most 200,000 rows in all.

## How it is verified

`KafkaEventStreamProviderTest#slowSubscriberOverflowEndsTheStream` (stream ends, overflow counted) and
`#subscriberThatKeepsUpIsNotCutOff`.

## Known gaps

- The number of subscribers is not limited, so the total memory is not bounded.
- No test runs a slow and a fast subscriber side by side.

Capability: [Real-time Streaming](../real-time-streaming.md).
