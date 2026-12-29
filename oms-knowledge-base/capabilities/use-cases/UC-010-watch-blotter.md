---
type: Use Case
title: "Watch orders live on the blotter"
description: "A trader sees orders and fills change live, filtered to what they care about."
tags: [use-case, blotter, live-updates, streaming]
status: stable
updated: "2026-12-28T23:02:13Z"
id: "UC-010"
actors: [/capabilities/actors/trader.md]
capability: "/capabilities/real-time-streaming.md"
---
# UC-010 Watch orders live on the blotter

A trader sees orders and fills change live, filtered to what they care about.

Capability: [real-time-streaming](../real-time-streaming.md). Actors: [Trader](../actors/trader.md).

## Preconditions

- The user is signed in, and the streaming service reaches Kafka and the query API.

## Main Flow

1. The blotter subscribes with a filter.
2. The streaming service sends the matching rows, a marker, and then every later change.
3. A row that no longer matches the filter leaves the blotter.

## Alternative Flows

- The connection drops: the blotter keeps its rows, marks them as not live, and reconnects by itself with a new snapshot.
- The filter names something that cannot be filtered: the stream is refused with the reason.
- The blotter does not keep up: its stream ends and it subscribes again.

## Postconditions

- The blotter shows the current orders and fills of the accounts the user may see.

## Requirements

- [FR-025 Filter streamed orders and executions](../functional-requirements/FR-025-filter-streams.md)
- [FR-026 Map OMS messages to blotter records](../functional-requirements/FR-026-map-blotter-records.md)
- [FR-080 Send a snapshot, then live changes](../functional-requirements/FR-080-send-a-snapshot-then-live-changes.md)
- [FR-081 Reconnect live views by themselves](../functional-requirements/FR-081-reconnect-live-views-by-themselves.md)
- [NFR-018 No stream event is lost with several instances](../non-functional-requirements/NFR-018-no-stream-event-is-lost-with-several-instances.md)
- [NFR-019 A slow subscriber cannot exhaust the service](../non-functional-requirements/NFR-019-a-slow-subscriber-cannot-exhaust-the-service.md)
- [NFR-031 The live blotter keeps up](../non-functional-requirements/NFR-031-the-live-blotter-keeps-up.md)
