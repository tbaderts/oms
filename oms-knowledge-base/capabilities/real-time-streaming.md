---
type: Capability
title: "Real-time Streaming"
description: "Pushing live orders and executions to the trade blotter over RSocket, after an initial snapshot."
tags: [streaming, rsocket, trade-blotter]
status: draft
updated: "2026-12-03T13:00:00Z"
maturity: "implemented"
commands: []
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-streaming-service/src/main/java/org/example/streaming/controller/TradeBlotterController.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/example/streaming/service/KafkaEventStreamProvider.java"
  - resource: "repo:oms-streaming-service/src/main/resources/application.yml"
---
# Real-time Streaming

## Summary

The streaming service gives the UI a snapshot of orders and executions and then every change as it happens.

## Actors

Admin UI / trade blotter users.

## Behaviour

RSocket routes `orders.stream`, `executions.stream` and `health` (`TradeBlotterController`). Each
snapshot comes from the oms-core [Query API](../domain/interfaces/query-api.md) at subscription time
(orders: `/search`; executions: `/executions/search`); live updates from the `oms_orders` and
`oms_executions` topics. Metadata over HTTP under `/trade-blotter`. The service holds no orders or
executions (SPEC-0071) and replays no past events to a new subscriber (SPEC-0092): see
[Streaming Service](../architecture/context/streaming-service.md).

The live part of a subscription is attached before its snapshot is read (SPEC-0092): events that
arrive during the read are held and follow `SNAPSHOT_END`, then judged against the snapshot's
versions as below.

Fills come from `oms_executions` (since SPEC-0071; SPEC-0019 to SPEC-0070 read
`oms_order_executions`, the fill with its order, which is for booking). Each event carries the
execution's own fields, including its instrument (SPEC-0069), not the order's.
Its `status` follows the execution search (SPEC-0044, SPEC-0030): a record naming another execution in
`execRefId` is a correcting execution, APPLIED; otherwise ExecType H is BUSTED, G CORRECTED, and
anything else APPLIED. A bust or correction therefore updates the original row live.

After the snapshot, live order events are deduplicated **per order on the event version**: a live
event whose `eventId` is at or below the snapshot's `eventVersion` for the same order is dropped,
because the snapshot already holds that state or a newer one. Newer events, and events for orders
the snapshot does not hold, pass. `eventId` on both sides is the order's event-log version (the
snapshot takes it from the Query API's `OrderDto.eventVersion`, live events from
`OrderMessage.eventId`). Before SPEC-0057 `OmsQueryClient` did not read `eventVersion`, so this
deduplication never applied to real snapshots.

**Bounded snapshot and its end marker (SPEC-0057).**
- **The client says how many snapshot rows it keeps.** `StreamFilter.snapshotLimit` is optional.
  Without it, the snapshot is unbounded, as before. It is kept within 0 and 100,000.
- **Orders:**
  - `OmsQueryClient.fetchOrderSnapshot` pages the Query API newest first (`sort=id,DESC`) and
    stops at the limit.
  - The first page's `totalElements` is the matching count.
  - If oms-core is down, the subscription ends with an error (since SPEC-0071; before, cached
    orders were sent).
- **Executions:**
  - `OmsQueryClient.fetchExecutionSnapshot` pages the execution search the same way, newest stored
    first, up to the limit (SPEC-0071; before, the in-memory cache).
  - `executions.stream` now honours `includeSnapshot`; without it, only live fills follow.
  - The filter is applied inside the provider, so it never drops the marker.
  - A live fill the snapshot already accounted for, at the same or a lower `orderVersion`, is
    skipped, including one that arrived during the snapshot read.
- **The marker.** After the last snapshot row, a `SNAPSHOT_END` event carries `snapshotTotal`:
  how many rows matched, including those beyond the limit. Live events follow it.

**Back-pressure (SPEC-0057).**
- oms-ui requests events in batches of 256, over RSocket REQUEST_N.
- On the server, the live part of each stream holds at most `streaming.subscriber.max-pending`
  (default 10,000, env `SUBSCRIBER_MAX_PENDING`) unrequested events for one subscriber, counted
  from subscription time, so events held during the snapshot read count too (SPEC-0092). Past that,
  its stream ends with an error, which the blotter shows with Retry. The merge of snapshot and live
  prefetches up to 32 further events, so the effective bound is `max-pending` + 32.
- Each overflow is logged at WARN and counted in `oms_streaming_subscriber_overflow_total{route}`.

## Use cases

- [UC-010 Watch orders live on the blotter](use-cases/UC-010-watch-blotter.md)

## Requirements

- [FR-025 Filter streamed orders and executions](functional-requirements/FR-025-filter-streams.md)
- [FR-026 Map OMS messages to blotter records](functional-requirements/FR-026-map-blotter-records.md)

## Interfaces and domain

[Kafka Topics](../domain/interfaces/message-api.md); component [Streaming Service](../architecture/context/streaming-service.md).

## Detailed specifications

- [Trade Blotter Backend Component Specification](../architecture/concepts/event-streaming.md)

## Known gaps

- The RSocket routes have no automated tests. The snapshot-then-stream merge, the snapshot limit and
  marker, and the overflow bound are covered at unit level (`KafkaEventStreamProviderTest`,
  `OmsQueryClientTest`, with mocked Kafka and a stubbed Query API).
- `/api/test` endpoints (`TestStreamController`) are diagnostics, not a product interface.

## Verification

`FilterServiceTest`, `OrderMessageMapperTest`, `MetadataServiceTest`, `KafkaEventStreamProviderTest`,
`OmsQueryClientTest`, `StreamFilterTest`. Conventions: [Testing Patterns](../delivery/testing.md).
