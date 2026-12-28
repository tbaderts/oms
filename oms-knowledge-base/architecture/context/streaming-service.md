---
aliases: [architecture/streaming-service]
type: Component
title: "Streaming Service"
description: "Spring Boot service that streams orders and executions to the UI over RSocket."
tags: [component, rsocket, streaming]
status: draft
updated: "2026-12-28T08:56:02Z"
component: "streaming-service"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-streaming-service/src/main/java/org/example/streaming/StreamingServiceApplication.java"
  - resource: "repo:oms-streaming-service/src/main/resources/application.yml"
  - resource: "repo:oms-streaming-service/src/main/java/org/example/streaming/service/KafkaEventStreamProvider.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/example/streaming/service/FilteredRows.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/example/streaming/client/OmsQueryClient.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/example/streaming/config/KafkaConfig.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/example/streaming/kafka/LivePositions.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/example/streaming/kafka/KafkaReadingHealthIndicator.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/example/streaming/kafka/errors/RecordErrorPolicy.java"
---
# Streaming Service

Consumes `oms_orders` and `oms_executions` (Reactor Kafka), takes each subscription's initial
snapshot from the oms-core Query API, and serves the RSocket routes `orders.stream`,
`executions.stream` and `health` over WebSocket (port 7000). Capability:
[Real-time Streaming](../../capabilities/real-time-streaming.md).

**It holds no orders or executions (SPEC-0071), and no past events (SPEC-0092).** Every snapshot is
read from the database, through the query API, when a subscription asks for it, so what the blotter
shows matches what the OMS stores: an order or fill deleted from the tables is not shown again after
a reload. The former in-memory caches, their startup load from the order-execution projection
(SPEC-0067) and the routes that served them (`blotter.stream`, `orders.snapshot`,
`executions.snapshot`) were removed in SPEC-0071.

Until SPEC-0092 the live sinks replayed their last 100 events to every new subscriber, to cover
events published while its snapshot was read. That re-sent events of orders deleted since, or beyond
the snapshot limit, and still lost events when more than 100 arrived during a read. Each live event
now goes only to the subscribers connected when it arrives.

## Snapshots

- **Orders:** the newest matching orders from `GET /api/query/search`, then live order messages
  from `oms_orders`.
- **Executions:** the newest matching stored fills from the
  [execution search](../../domain/interfaces/query-api.md#execution-search)
  (`GET /api/query/executions/search`, newest stored first), then live fills from `oms_executions`:
  the `Execution` record, the fill as the venue reported it with its instrument (SPEC-0069),
  without its order's fields.
- **Both:** at most the client's snapshot limit, then `SNAPSHOT_END` with the matching count (the
  search's `totalElements`).
  - **Read on by id (SPEC-0173).** After a page the service asks for the rows with a lower id than the last one
    (`id__lt`), not for the next page number. So orders that enter or leave the result meanwhile move no other row to
    another page, and none is missed or read twice. See
    [what a snapshot contains](../../capabilities/real-time-streaming.md#what-a-snapshot-contains-when-orders-change-meanwhile-spec-0173).
  - **Deploy oms-core first.** An oms-core before query API 3.6.0 ignores `id__lt` and would answer with the first
    page again. The service notices, logs an error, and ends the subscription with "oms-core does not support reading
    on by id; deploy it first". Snapshots of one page (500 rows) are not affected.
  - **Live attached first (SPEC-0092).** The live part is subscribed when the subscription starts,
    before the snapshot is read (`Flux.mergeSequential`). Events arriving during the read are held
    and follow `SNAPSHOT_END`, in arrival order, however many there are, within the per-subscriber
    bound (`streaming.subscriber.max-pending`).
  - Live events at or below the version the snapshot showed for that order or fill are dropped for
    that subscription, including those held during the read; they are judged after `SNAPSHOT_END`.
  - A Kafka redelivery between snapshots is not filtered on the server; oms-ui ignores a
    version it already shows and does not count it as new. A subscription with a filter does drop a repeated fill.
  - **With a filter (SPEC-0169)** the service remembers, for each subscription, the key and version of the rows it
    sent (`FilteredRows`), and sends a `LEAVE` event when one stops matching. See
    [Rows that leave a filter](../../capabilities/real-time-streaming.md#rows-that-leave-a-filter-spec-0169).
    A change is judged when it arrives, so only what the subscriber gets takes room in its pending events.
  - A blotter left open while the tables are cleaned keeps its rows until it reloads.
- **oms-core unreachable:** a subscription that asks for a snapshot ends with an error (the blotter
  says that its rows are not live and subscribes again, SPEC-0174); a live-only subscription is unaffected. There is no cached fallback.
- **Kafka:** every start has a consumer group of its own, and both receivers start at the end of their topic
  (executions since SPEC-0071, orders since SPEC-0092), since history comes from the snapshot. See
  [Several instances](#several-instances-spec-0176).
- **Kafka failures (SPEC-0077).** The receivers read values as bytes; each record is decoded and
  handled through `RecordErrorPolicy`, one at a time, following the
  [Kafka error policy](../patterns/kafka-messaging.md#error-policy-every-consumer-and-producer).
  - A retryable failure is retried for `kafka.error-policy.retry-for` (`KAFKA_RETRY_FOR`, PT2M).
  - After that, or at once for a record that cannot be decoded or a failure that cannot succeed,
    the record goes to `oms_orders.oms-streaming-service.DLT` or
    `oms_executions.oms-streaming-service.DLT`, created at startup.
  - The stream carries on with the next record. Before SPEC-0077 a record that could not be
    deserialized failed inside the Kafka client, where no error handling could reach it.
  - An offset is acknowledged only once its record was emitted or dead-lettered.
- Execution events carry the fill's `rootOrderId` (SPEC-0128), from the Avro `Execution` record or,
  for snapshot rows, the execution search. It is a filter field too, so a client order's detail can
  follow the fills of all its market orders.
- Execution filters apply to execution fields (`orderId`, `rootOrderId`, `symbol`, `execType`, `lastMkt`, …), the
  same for snapshot and live fills; the snapshot passes them to the search as its filters. A live
  fill's `status` follows its FIX ExecType (H busted, G corrected, otherwise applied), as the
  search reports it for stored fills.

## Several instances (SPEC-0176)

Any number of instances may run on one Kafka, behind a load balancer. Each one reads every order and fill, so a blotter
sees everything whichever instance it is connected to. An instance that starts or stops costs the others nothing.

- **A group for each start.** Kafka shares a topic out among the members of a group, so two instances in one group would each
  get half of the events. `KafkaConfig` therefore names the group `streaming-service-<8 hex digits>` at random and logs it.
  There is no setting for it: the former `CONSUMER_GROUP` is ignored. The groups of stopped instances stay on
  the broker, empty, for its offset retention (7 days); the lag alert and the panels leave them out.
- **Positions in the process.** `LivePositions` keeps the next offset of each partition. The first assignment starts at the
  end. When a consumer is lost and built again, it goes on there, also on a partition that had no event yet, for which
  the broker has no offset. Offsets are still committed, but only so that the lag can be measured.
- **Refused until it reads.** Until both topics are assigned, a subscription ends with "The streaming service is starting.
  Try again in a few seconds.", because its snapshot would be followed by a gap. oms-ui tries again by itself (SPEC-0174).
- **Readiness.** `/actuator/health/readiness` answers 503 until then (`kafkaReading`). Point a load balancer at it. A
  Kafka that is lost later does not make the instance unready: no event is lost by it, and all instances lose it together.
- **Dead letters.** Each instance parks its own copy of a record that it cannot handle, with the same original topic, partition
  and offset in the headers.

Context: [System Context](system-context.md).
