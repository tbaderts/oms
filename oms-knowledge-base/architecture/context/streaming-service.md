---
aliases: [architecture/streaming-service, architecture/concepts/event-streaming, oms-concepts/streaming-architecture]
type: Component
title: "Streaming Service"
description: "The service that streams orders and executions to the trade blotter over RSocket: snapshot then live events, version and filter handling, Kafka failures, running several instances, settings."
tags: [component, rsocket, streaming]
status: stable
updated: "2026-12-28T22:49:29Z"
component: "streaming-service"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-streaming-service/src/main/java/org/omslab/streaming/StreamingServiceApplication.java"
  - resource: "repo:oms-streaming-service/src/main/resources/application.yml"
  - resource: "repo:oms-streaming-service/src/main/java/org/omslab/streaming/service/KafkaEventStreamProvider.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/omslab/streaming/service/FilteredRows.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/omslab/streaming/client/OmsQueryClient.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/omslab/streaming/config/KafkaConfig.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/omslab/streaming/kafka/LivePositions.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/omslab/streaming/kafka/KafkaReadingHealthIndicator.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/omslab/streaming/kafka/errors/RecordErrorPolicy.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/omslab/streaming/service/LateVersionFilter.java"
  - resource: "repo:oms-streaming-service/src/test/java/org/omslab/streaming/service/KafkaEventStreamProviderTest.java"
  - resource: "repo:oms-streaming-service/src/test/java/org/omslab/streaming/kafka/EntitledStreamIntegrationTest.java"
  - resource: "repo:oms-streaming-service/src/test/java/org/omslab/streaming/kafka/TwoInstancesIntegrationTest.java"
relations:
  dependsOn: [/architecture/context/oms-contracts.md, /architecture/context/oms-core.md]
  decidedBy: [ADR-007]
---
# Streaming Service

`oms-streaming-service` feeds the trade blotter with live rows. It consumes `oms_orders` and
`oms_executions`, reads each subscription's first rows from oms-core, and serves the RSocket routes
`orders.stream`, `executions.stream` and `health` over WebSocket on port 7000. HTTP on port 8092 serves
health and metadata. What a user sees is in
[Real-time Streaming](../../capabilities/real-time-streaming.md); the other services are in the
[C4 Model](c4-model.md).

**It stores no orders, executions or past events.** Every snapshot is read from the database through the
query API when a subscription asks for it. A live event goes only to the subscribers connected when it
arrives.

**Access.** Each stream request carries the subscriber's bearer token. The service validates it, streams
only the accounts of the token's `oms_accounts` claim, and reads the snapshot from oms-core with the same
token ([ADR-007](../decisions/ADR-007-development-identity-provider.md)).

## Snapshots

A subscription gets the stored rows first, then `SNAPSHOT_END` with the matching count, then live events.

| Stream | Snapshot from oms-core | Live events from |
|---|---|---|
| Orders | the newest matching orders (`GET /api/query/search`) | `oms_orders` |
| Executions | the newest matching stored fills ([execution search](../../domain/interfaces/query-api.md#execution-search)) | `oms_executions`: the fill as the venue reported it, without its order's fields |

- **Size:** at most the client's snapshot limit, read in pages of 500 rows.
- **Read on by id.** After a page the service asks for the rows with a lower id (`id__lt`), so orders
  that change meanwhile move no other row to another page
  ([what a snapshot contains](../../capabilities/real-time-streaming.md#what-a-snapshot-contains-when-orders-change-meanwhile-spec-0173)).
  An oms-core with a query API before 3.6.0 ignores that filter. The service notices, and ends the
  subscription with an error that says to deploy oms-core first.
- **Live attached first.** The live part is subscribed before the snapshot is read. Events that arrive
  during the read are held and follow `SNAPSHOT_END` in arrival order.
- **oms-core unreachable:** a subscription that asks for a snapshot ends with an error; oms-ui says that
  its rows are not live and subscribes again. A live-only subscription is not affected.

A blotter that stays open keeps its rows until it reloads, also when rows are deleted from the database.

### Versions and filters of live events

These rules decide which live events a subscriber gets:
- **Old versions are dropped.** An event at or below the version that the snapshot showed is not sent.
  `LateVersionFilter` drops late and repeated order messages; it remembers the last 100,000 orders
  (`LATE_VERSION_FILTER_MAX_ORDERS`).
- **Rows that stop matching.** With a filter, the service remembers the rows it sent (`FilteredRows`)
  and sends a `LEAVE` event when one no longer matches
  ([Rows that leave a filter](../../capabilities/real-time-streaming.md#rows-that-leave-a-filter-spec-0169)).
- **Execution filters** apply to execution fields (`orderId`, `rootOrderId`, `symbol`, `execType`,
  `lastMkt` and others), the same for stored and live fills. `rootOrderId` lets a client order's detail
  follow the fills of all its market orders.
- **Slow clients.** At most 10,000 events (`SUBSCRIBER_MAX_PENDING`) wait for one subscriber. Past that,
  its stream ends with an error and a new subscription starts with a snapshot.

## Kafka failures of the streaming service

A record that cannot be processed never stops the stream. The receivers read values as bytes, and
`RecordErrorPolicy` decodes and handles one record at a time, following the
[Kafka error policy](../patterns/kafka-messaging.md#error-policy-every-consumer-and-producer):
- a retryable failure is retried for `KAFKA_RETRY_FOR` (PT2M);
- after that, or at once for a record that cannot be decoded, the record goes to
  `oms_orders.oms-streaming-service.DLT` or `oms_executions.oms-streaming-service.DLT`;
- an offset is acknowledged only once its record was sent on or dead-lettered.

## Several instances (SPEC-0176)

Any number of instances may run on one Kafka, behind a load balancer. Each one reads every order and
fill, so a blotter sees everything whichever instance it is connected to.

- **A consumer group for each start.** Two instances in one group would each get half of the events.
  `KafkaConfig` therefore names the group `streaming-service-<8 hex digits>` at random and logs it; there
  is no setting for it. The empty groups of stopped instances stay on the broker for its offset
  retention.
- **Positions in the process.** `LivePositions` keeps the next offset of each partition. The first
  assignment starts at the end of the topic, because history comes from the snapshot. A consumer that is
  lost and built again goes on where it was. Offsets are committed only so that the lag can be measured.
- **Refused until it reads.** Until both topics are assigned, a subscription ends with "The streaming
  service is starting. Try again in a few seconds.", and oms-ui tries again by itself.
- **Readiness.** `/actuator/health/readiness` answers 503 until then (`kafkaReading`); point a load
  balancer at it. Losing Kafka later does not make the instance unready.
- **Dead letters.** Each instance parks its own copy of a record that it cannot handle, with the same
  original topic, partition and offset in the headers.

## Known gaps of the streaming service

- Its HTTP endpoints need no token. They expose metadata, health and metrics, no orders
  ([TD-33](../technical-debt/technical-debt-register.md#open-debt)).
