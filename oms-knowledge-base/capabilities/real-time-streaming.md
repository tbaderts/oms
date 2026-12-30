---
type: Capability
title: "Real-time Streaming"
description: "Pushing orders and fills live to the trade blotter over RSocket: first the current rows, then every change, filtered and limited to the entitled accounts."
tags: [streaming, rsocket, live-updates, trade-blotter, snapshot, filter]
status: stable
updated: "2026-12-29T00:37:16Z"
maturity: "implemented"
commands: []
features: ["rsocket:orders.stream", "rsocket:executions.stream", "http:/trade-blotter/metadata", "http:/trade-blotter/metadata/orders", "http:/trade-blotter/metadata/executions", "http:/trade-blotter/status"]
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-streaming-service/src/main/java/org/omslab/streaming/controller/TradeBlotterController.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/omslab/streaming/service/KafkaEventStreamProvider.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/omslab/streaming/client/OmsQueryClient.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/omslab/streaming/service/FilterFields.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/omslab/streaming/service/FilteredRows.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/omslab/streaming/security/AccountEntitlement.java"
  - resource: "repo:oms-streaming-service/src/test/java/org/omslab/streaming/service/KafkaEventStreamProviderTest.java"
  - resource: "repo:oms-streaming-service/src/test/java/org/omslab/streaming/service/FilterCasesTest.java"
  - resource: "repo:oms-streaming-service/src/test/java/org/omslab/streaming/service/FilteredRowsTest.java"
  - resource: "repo:oms-streaming-service/src/test/java/org/omslab/streaming/security/RSocketAuthenticationIntegrationTest.java"
  - resource: "repo:oms-streaming-service/src/test/java/org/omslab/streaming/kafka/EntitledStreamIntegrationTest.java"
  - resource: "repo:oms-streaming-service/src/test/java/org/omslab/streaming/kafka/TwoInstancesIntegrationTest.java"
relations:
  dependsOn:
    - /architecture/context/streaming-service.md
    - /capabilities/event-publication.md
    - /capabilities/order-query.md
---
# Real-time Streaming

A blotter subscribes to orders or executions and gets the matching rows, then every change as it happens.

## What a subscriber receives

1. **A snapshot:** the stored rows, newest first, up to the limit the client sets.
2. **A marker,** `SNAPSHOT_END`, with the number of matching rows.
3. **Live changes** from Kafka. Those that arrive during the snapshot follow the marker, and a version the
   snapshot already showed is not sent again.

Every stream needs a valid token. A subscriber gets only the accounts its token names. The accounts are read
once, when it subscribes. A fill that is busted or corrected updates its row.

### What a snapshot contains when orders change meanwhile (SPEC-0173)

A large snapshot takes several reads, and orders go on changing between them.

- **Each matching row is in at most one page.** A row that enters or leaves the result does not move others.
- **A row has the state it had when its page was read.** A later change follows as a live event.
- **A row created meanwhile** arrives as a live event after the marker.
- **The count** in the marker is that of the first page.

### What a stream filters on (SPEC-0170)

A condition means the same as in the order and execution search; the rules are in
[FR-025](functional-requirements/FR-025-filter-streams.md).

| | Orders | Executions |
|---|---|---|
| Text: equals, contains | `orderId`, `rootOrderId`, `parentOrderId`, `clOrdId`, `account`, `symbol`, `securityId` | `execId`, `orderId`, `rootOrderId`, `symbol`, `securityId`, `execType`, `lastMkt` |
| Number: equals, comparisons, between | `price`, `orderQty`, `cashOrderQty` | `lastQty`, `lastPx`, `cumQty`, `leavesQty`, `avgPx` |
| Time: equals, comparisons, between | `sendingTime`, `transactTime`, `expireTime` | `transactTime` |
| Enum: equals, one of | `side`, `ordType`, `state`, `cancelState` | `status` |

Any other filter is refused before a row is sent: the stream ends with code `0x301` and a message that names
the condition. The blotter shows it and does not try again until the filter changes.

### Rows that leave a filter (SPEC-0169)

When a row the subscriber was sent changes so that it no longer matches, the subscriber gets a `LEAVE` event.
Without it a blotter filtered on LIVE would go on showing a filled order.

- It names the row and the version, and nothing else of the order or fill.
- Nothing is sent about a row the subscriber never got.
- A row that matches again later comes back as an ordinary event.
- A stream without a filter never sends `LEAVE`.

## When a stream ends

- **The stream ends with an error** when oms-core cannot give the snapshot, the service does not read Kafka yet,
  the token is not valid at the start, or more than 10,000 events wait for this subscriber. The blotter
  subscribes again by itself.
- **Kafka fails later:** running streams stay open without new events, and go on when Kafka is back. The blotter
  does not mark its rows as not live meanwhile.
- **Several instances:** each reads every event, so any of them can serve any blotter.

## Actors and use cases of real-time streaming

- [UC-010 Watch orders live on the blotter](use-cases/UC-010-watch-blotter.md): [Trader](actors/trader.md)

## Requirements of real-time streaming

- [FR-025 Filter streamed orders and executions](functional-requirements/FR-025-filter-streams.md)
- [FR-026 Map OMS messages to blotter records](functional-requirements/FR-026-map-blotter-records.md)
- [FR-080 Send a snapshot, then live changes](functional-requirements/FR-080-send-a-snapshot-then-live-changes.md)
- [NFR-018 No stream event is lost with several instances](non-functional-requirements/NFR-018-no-stream-event-is-lost-with-several-instances.md)
- [NFR-019 A slow subscriber cannot exhaust the service](non-functional-requirements/NFR-019-a-slow-subscriber-cannot-exhaust-the-service.md)

## Interfaces and details of real-time streaming

- [Streaming Service](../architecture/context/streaming-service.md): snapshots, versions, instances and Kafka failures
- [Message API](../domain/interfaces/message-api.md)
- [Admin UI: Blotter data modes](../ui/admin-ui.md#blotter-data-modes): what the blotter does with the stream

## Known gaps of real-time streaming

- A change to a user's accounts reaches a running stream only after it subscribes again.
- While Kafka is away, a blotter does not show that its rows are no longer live (TD-41).
- The HTTP endpoints of the service need no token (TD-33).
