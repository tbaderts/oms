---
type: Capability
title: "Real-time Streaming"
description: "Pushing live orders and executions to the trade blotter over RSocket, after an initial snapshot."
tags: [streaming, rsocket, trade-blotter]
status: draft
updated: "2026-12-27T17:09:27Z"
maturity: "implemented"
commands: []
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-streaming-service/src/main/java/org/example/streaming/controller/TradeBlotterController.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/example/streaming/service/KafkaEventStreamProvider.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/example/streaming/client/OmsQueryClient.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/example/streaming/service/FilterFields.java"
  - resource: "repo:oms-streaming-service/src/main/resources/application.yml"
  - resource: "repo:oms-streaming-service/src/main/java/org/example/streaming/security/RSocketSecurityConfig.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/example/streaming/security/AccountEntitlement.java"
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

A snapshot order carries the same fields as a live one where both sources have them:
- **`sequenceNumber`** equals the `eventId`, as on live orders (SPEC-0114).
- **`rejectReason` and `notices`** come from the search response (SPEC-0172). Before, `OmsQueryClient` did not read them, and a
  snapshot order had neither until its next live update. The time of a notice is cut to milliseconds, which is
  what a live message has. A notice with a severity or a time that cannot be read arrives without that value.
- **The guard:** `SnapshotFieldsTest` sends a search response through the real client and provider. Every field that oms-ui lists in
  `streamedFields.json` must arrive with the value of the response. `StreamedFieldsTest` checks the same list for live messages.

**Authentication and account entitlements (SPEC-0105).**
- **Every stream request carries the caller's bearer token.** `orders.stream` and
  `executions.stream` need it as `message/x.rsocket.authentication.v0` bearer metadata on each
  request; oms-ui adds it from its Keycloak session. Without a token, or with an invalid or expired
  one, the stream ends with an error before anything is sent. This is a breaking change for ad-hoc
  RSocket clients. `health` needs no token.
- **The service validates the token as oms-core does** (issuer, signature, audience; env
  `OMS_AUTH_ISSUER_URI`, `OMS_AUTH_JWK_SET_URI`, `OMS_AUTH_AUDIENCE`). It no longer holds a
  client-credentials token of its own: the snapshot is read from the Query API **with the
  subscriber's token**, so the Query API's entitlement filter shapes it.
- **Live events are filtered by account.** A live order or fill passes only if the subscriber's
  `oms_accounts` claim names its account, or holds `*`. Fills carry the order's `account` on
  `oms_executions` since SPEC-0105; a fill without it (written before) reaches only all-accounts
  subscribers. A token without the claim gets an empty snapshot and no live events.
- **Entitlements are read once, at subscription.** A change to the user's accounts applies to the
  next subscription, not to a running stream.
- The development SSE endpoint `/api/test/orders/stream` was removed: it streamed every order with
  no token.

**Bounded snapshot and its end marker (SPEC-0057).**
- **The client says how many snapshot rows it keeps.** `StreamFilter.snapshotLimit` is optional.
  Without it, the snapshot is unbounded, as before. It is kept within 0 and 100,000.
- **Orders:**
  - `OmsQueryClient.fetchOrderSnapshot` reads the Query API newest first (`sort=id,DESC`), each
    page on from the last id of the one before (SPEC-0173), and stops at the limit.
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
  its stream ends with an error, and the blotter subscribes again by itself (below). The merge of snapshot and live
  prefetches up to 32 further events, so the effective bound is `max-pending` + 32.
- Each overflow is logged at WARN and counted in `oms_streaming_subscriber_overflow{route}`.

### When a stream ends (SPEC-0174)

- **The blotter subscribes again by itself** after 3, 6, 12, 24, then every 48 s, with a token fetched for each try. It
  shows its old rows meanwhile, marked as not live, and swaps them when the new snapshot is in
  ([Admin UI](../ui/admin-ui.md#blotter-data-modes)).
- **A refused filter is the exception.** The server ends that stream with the RSocket error code `0x301`, every other one with
  `0x201` (APPLICATION_ERROR). A client can so tell that the same subscription would be refused again.

### What a snapshot contains when orders change meanwhile (SPEC-0173)

A large snapshot takes several requests, and orders go on changing between them.
- **Each matching row is in at most one page.** The service reads on from the last row's id, not by page number, so a row
  that enters or leaves the result moves no other. Before, an order that left the filter pushed another one out of sight,
  which then stayed missing until its next change.
- **A row has the state it had when its page was read.** A change before that is in the page, and its live event is
  dropped; a later one follows as a live event after `SNAPSHOT_END`.
- **A row created meanwhile** arrives as a live event, held until `SNAPSHOT_END`. If a page has it too, the live event is
  dropped by its version. That can happen with two oms-core instances: each takes ids in blocks of 50, so the newer row
  can have the lower id.
- **`snapshotTotal`** is the matching count when the first page was read.
- **oms-ui never goes back.** The blotter compares versions itself: a row that is not newer than the one it shows
  changes nothing ([Admin UI](../ui/admin-ui.md)).

### Rows that leave a filter (SPEC-0169)

A live change that does not match a subscription's filter is not sent. When the change takes away a row the
subscription **was sent**, in the snapshot or live, it gets a leave event instead, so the blotter does not go on
showing a filled order as `LIVE`:

```json
{"eventType": "LEAVE", "orderId": "O-1", "eventId": 4, "sequenceNumber": 4, "timestamp": "…", "order": null}
{"eventType": "LEAVE", "orderId": "O-1", "execId": "E-1", "sequenceNumber": 7, "timestamp": "…", "execution": null}
```

- It names the row and the version of the change, and nothing else of the order or fill: what they look like now
  is outside the filter.
- Nothing is sent about a row the subscription never got: one that never matched, one beyond the snapshot limit,
  or one of an account the subscriber may not see.
- Changes during the snapshot read are taken into account: after `SNAPSHOT_END` the subscription gets the newest
  change of each row, as the row or as its leave event.
- A row that left comes back as an ordinary event when a newer version matches again. For one row, the versions a
  subscription with a filter receives only rise, also for fills: a repeated or older version is not sent.
- `FilteredRows` holds the keys and versions, in memory for the time of the subscription: at most 200,000 shown
  rows, twice the largest snapshot limit, and as many that left, the ones used longest ago forgotten first.
- Changes are judged when they arrive, so only events the subscription gets count toward `max-pending`. The matching
  rows held during the snapshot read are bounded by `max-pending` as well, apart from the live events after it, so
  such a subscription holds at most twice that number for a short time.
- A subscription **without** a filter gets every change as before and never a leave event.

### What a stream filters on (SPEC-0170)

A condition means the same in the snapshot, which oms-core's search answers, and for a live event, which `FilterService`
judges. The rules are in [FR-025](functional-requirements/FR-025-filter-streams.md); the same test cases run on both.

| | Orders | Executions |
|---|---|---|
| Text: equals, contains | `orderId`, `rootOrderId`, `parentOrderId`, `clOrdId`, `account`, `symbol`, `securityId` | `execId`, `orderId`, `rootOrderId`, `symbol`, `securityId`, `execType`, `lastMkt` |
| Number: equals, comparisons, between | `price`, `orderQty`, `cashOrderQty` | `lastQty`, `lastPx`, `cumQty`, `leavesQty`, `avgPx` |
| Time: equals, comparisons, between | `sendingTime`, `transactTime`, `expireTime` | `transactTime` |
| Enum: equals, one of | `side`, `ordType`, `state`, `cancelState` | `status` |

- **Any other filter is refused** (code `0x301`) when the client subscribes, before oms-core is asked for anything: the stream ends
  with an RSocket error whose message starts with `Filter not accepted:` and names the condition and the
  reason. The service logs one warning with the subscriber. The blotter shows the message until a new filter is applied.
- **A fill's `orderVersion` is not filterable**, although the search knows it: a bust publishes a newer version while the
  stored fill keeps its own.
- **A fill taken off** (busted, whacked or corrected) is published with ExecType H or G and the order's new quantities,
  but stays stored as it was. Its message carries the stored `execType`, `cumQty`, `leavesQty` and `avgPx` as `stored`
  ([Kafka Topics](../domain/interfaces/message-api.md)), and a filter on one of these reads that. So a fill shown for
  `execType = FILL` stays in the blotter after its bust, as it does in a new snapshot.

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

- The snapshot-then-stream merge, the snapshot limit and marker, and the overflow bound are covered
  at unit level (`KafkaEventStreamProviderTest`, `OmsQueryClientTest`, with mocked Kafka and a
  stubbed Query API). Authentication over the real RSocket server is covered by
  `RSocketAuthenticationIntegrationTest`, entitlement filtering against Kafka by
  `EntitledStreamIntegrationTest` (SPEC-0105).
- `/api/test` endpoints (`TestStreamController`) are diagnostics, not a product interface.

## Verification

`FilterServiceTest`, `FilterCasesTest`, `FilterFieldsTest`, `FilteredRowsTest`, `OrderMessageMapperTest`, `MetadataServiceTest`, `KafkaEventStreamProviderTest`,
`OmsQueryClientTest`, `StreamFilterTest`, `AccountEntitlementTest`, `RSocketAuthenticationIntegrationTest`,
`EntitledStreamIntegrationTest`. Conventions: [Testing Patterns](../delivery/testing.md).
