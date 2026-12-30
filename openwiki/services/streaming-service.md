---
type: service
title: Streaming Service
description: oms-streaming-service pushes live order and execution blotters to the UI over RSocket on a WebSocket. Each subscription needs a bearer token and gets a fresh snapshot from oms-core's query API, followed by the live Kafka events of the accounts it may see, filtered and deduplicated against the snapshot's versions. The service keeps no order state, applies per-subscriber back-pressure limits and runs in several instances.
tags: [streaming-service, rsocket, websocket, kafka, reactor, blotter, real-time]
verified:
  - by: openwiki/0.11.0
    at: 2026-12-30T17:27:07.520Z
sources:
  - id: openwiki-source-8e82fdc5ffb30680c09ee332
    resource: repo://oms-knowledge-base/architecture/context/c4-model.md
  - id: openwiki-source-8fe8486a7ecb86d7f1f77bdc
    resource: repo://oms-streaming-service/.env
  - id: openwiki-source-396de383a1762d0508a32bdd
    resource: repo://oms-streaming-service/build.gradle
  - id: openwiki-source-41648b19a75724bf2893eecc
    resource: repo://oms-streaming-service/README.md
  - id: openwiki-source-af2e97149591d812d0f02108
    resource: repo://oms-streaming-service/src/main/java/org/omslab/streaming/client/OmsQueryClient.java
  - id: openwiki-source-26b08560c2b63a3382981d92
    resource: repo://oms-streaming-service/src/main/java/org/omslab/streaming/config/KafkaConfig.java
  - id: openwiki-source-f0b9241e19f66b64b3b16cfd
    resource: repo://oms-streaming-service/src/main/java/org/omslab/streaming/controller/TradeBlotterController.java
  - id: openwiki-source-ca8f95896fb509afa224e8d2
    resource: repo://oms-streaming-service/src/main/java/org/omslab/streaming/kafka/errors/RecordErrorPolicy.java
  - id: openwiki-source-373509657a01714d3c82336f
    resource: repo://oms-streaming-service/src/main/java/org/omslab/streaming/mapper/ExecutionMessageMapper.java
  - id: openwiki-source-44ab14cf241671703862c301
    resource: repo://oms-streaming-service/src/main/java/org/omslab/streaming/model/StreamFilter.java
  - id: openwiki-source-33389b794567006c2375486b
    resource: repo://oms-streaming-service/src/main/java/org/omslab/streaming/service/FilteredRows.java
  - id: openwiki-source-7cf91644e10e0c35ee3eec2e
    resource: repo://oms-streaming-service/src/main/java/org/omslab/streaming/service/FilterService.java
  - id: openwiki-source-048c0a60faeb3954c4ed1d9f
    resource: repo://oms-streaming-service/src/main/java/org/omslab/streaming/service/KafkaEventStreamProvider.java
  - id: openwiki-source-e935eb4238d68f8a284013ab
    resource: repo://oms-streaming-service/src/main/java/org/omslab/streaming/service/LateVersionFilter.java
  - id: openwiki-source-b15618877503b8f612b512d3
    resource: repo://oms-streaming-service/src/main/resources/application.yml
  - id: openwiki-source-89e585302b1be9b2fbaf7138
    resource: repo://oms-streaming-service/src/test/java/org/omslab/streaming/model/StreamedFieldsTest.java
  - id: openwiki-source-0892134bb62d57ee9fad1932
    resource: repo://oms-ui/frontend/src/services/streamedFields.ts
generated: { by: "openwiki/0.11.0", at: "2026-12-30T17:27:07.520Z" }
---

# Streaming Service

`oms-streaming-service` feeds the UI's **live** blotters:

- HTTP on port **8092**.
- RSocket over WebSocket on port **7000**, at mapping path `/trade-blotter/stream`.

It is a reactive service built on Reactor Kafka and Spring RSocket. Since SPEC-0071 it **holds no
orders or executions**. Every snapshot is read from oms-core at the moment a client subscribes.

The container view is in the knowledge base's
[C4 Model](../../oms-knowledge-base/architecture/context/c4-model.md). Inside it:

```mermaid
flowchart LR
  ui["oms-ui SPA"]:::container
  core["oms-core :8090"]:::oms
  kc["Keycloak (token keys)"]:::ext
  ord(["Kafka oms_orders"]):::topic
  exe(["Kafka oms_executions"]):::topic
  dlt(["TOPIC.oms-streaming-service.DLT"]):::topic

  subgraph api["API layer"]
    sec["RSocketSecurityConfig (token per request)"]
    ctl["TradeBlotterController orders.stream, executions.stream, health"]
    meta["MetadataController /trade-blotter/metadata"]
  end
  subgraph app["Application layer"]
    prov["KafkaEventStreamProvider snapshot-then-live, dedup, back-pressure"]
  end
  subgraph dom["Domain layer"]
    filt["FilterService, FilteredRows"]
    late["LateVersionFilter"]
    sf["StreamFilter"]
  end
  subgraph pers["Persistence layer (external)"]
    qc["OmsQueryClient"]
  end
  subgraph msg["Messaging layer"]
    rcv["KafkaReceiver + hot sinks (keep nothing)"]
    dec["AvroRecordDecoder, Order/ExecutionMessageMapper"]
    pol["RecordErrorPolicy"]
    pos["LivePositions"]
  end

  ui --"RSocket over WebSocket :7000, bearer token per request" --> ctl
  ui --"HTTP metadata" --> meta
  ctl --> prov
  prov --> filt
  prov --> sf
  prov --"snapshot" --> qc
  qc --"REST /api/query/search, /api/query/executions/search, the subscriber's token" --> core
  sec --"validates token" --> kc
  ord --"OrderMessage (Avro)" --> rcv
  exe --"Execution (Avro)" --> rcv
  rcv --> dec --> late --> prov
  rcv --> pos
  rcv --> pol
  pol -."retries exhausted" .-> dlt

  classDef container fill:#438dd5,stroke:#2e6295,color:#fff
  classDef oms fill:#1168bd,stroke:#0b4884,color:#fff
  classDef ext fill:#8a8a8a,stroke:#6b6b6b,color:#fff
  classDef topic fill:#f5a623,stroke:#b87a14,color:#000
```

The service keeps no state between subscriptions: each one reads its own snapshot from oms-core and
then follows Kafka. There is no persistence layer of its own; the persistence subgraph above is the
external oms-core query API the snapshot reads through.

## RSocket routes

`TradeBlotterController`:

| Route | Pattern | Payload |
|---|---|---|
| `orders.stream` | request-stream | `StreamFilter` in, `OrderEvent`s out |
| `executions.stream` | request-stream | `StreamFilter` in, `ExecutionEvent`s out |
| `health` | request-response | liveness |

HTTP routes are `GET /trade-blotter/metadata[/orders|/executions]` (served by `MetadataController`),
which returns the field metadata of the streamed DTOs, and `GET /trade-blotter/status`.

**Authentication (SPEC-0105).** Both streams need a valid token in the metadata of the request; `health` and
the HTTP routes do not. The token travels on each request, not only at setup, so every subscription presents a
current token. The token decides which accounts the subscriber sees. See
[Security and Entitlements](../oms-core/security-and-entitlements.md).

## A subscription, step by step

```mermaid
sequenceDiagram
  participant UI as oms-ui SPA
  participant S as KafkaEventStreamProvider
  participant Q as oms-core query API
  participant K as Kafka sinks (oms_orders)

  UI->>S: RSocket request-stream orders.stream (StreamFilter, token)
  S->>K: join the hot sink, hold its events
  loop pages, each on from the last row's id
    S->>Q: REST GET /api/query/search (filter, the subscriber's token)
    Q-->>S: orders, each with eventVersion
  end
  S-->>UI: snapshot rows, then SNAPSHOT_END
  loop held events, then live ones
    K-->>S: OrderMessage (eventId)
    alt eventId <= the snapshot's version of that order
      S->>S: drop (the snapshot already shows it)
    else matches the filter and the accounts
      S-->>UI: OrderEvent
    else a row that was sent no longer matches
      S-->>UI: LEAVE (id and version only)
    end
  end
```

The live part is attached before the snapshot is read, and its events wait until the snapshot has ended.
Nothing published in between can be missed, and the version check removes the overlap.

`KafkaEventStreamProvider` handles each subscription:

1. **Ready?** Until the instance reads both topics, a subscription ends with a `NotReadingYetException`,
   because it would miss events (SPEC-0176).
2. **Filter check.** A filter that the live side cannot answer exactly as the search does is refused before
   anything is sent (SPEC-0170).
3. **Live events held.** The subscription joins the hot sink at once. The sinks keep nothing for later
   subscribers (SPEC-0092).
4. **Snapshot**, when the client asks for one. `OmsQueryClient` calls `/api/query/search` for orders or
   `/api/query/executions/search` for executions, with the subscriber's own token, so oms-core returns only
   the rows this subscriber may see. Each page continues from the id of the last row, so orders that change
   meanwhile hide no other row (SPEC-0173). The filter's `snapshotLimit` caps the number of rows. If oms-core
   cannot answer, the subscription ends with an error. There is **no cached fallback**.
5. **Deduplication.** The provider remembers the version of each order in the snapshot. A live event at or
   below it is dropped. Fills are compared by `orderVersion` in the same way. This only works because oms-core
   writes the version in the same transaction as the state. See
   [Query API, Metamodel and Projections](../oms-core/query-api-and-projections.md).
6. **Accounts.** Live events are limited to the accounts in the token. A record without an account reaches
   only a subscriber with access to every account.
7. **Rows that leave.** With a filter, a row that was sent and stops matching gets a `LEAVE` event, so the
   client can remove it (SPEC-0169). `FilteredRows` remembers which rows were sent.
8. **Back-pressure.** The client requests events in batches (RSocket request-n). For a subscriber that
   stops requesting, at most `streaming.subscriber.max-pending` (10 000) events are held, those waiting for
   the snapshot included. Past that, its stream **ends with an error** rather than growing server memory.

Before the sinks, `LateVersionFilter` drops an order message at or below the last version sent for that
order, so a redelivery or a late message reaches nobody (SPEC-0149). The filter is bounded at
`streaming.late-version-filter.max-orders` (100 000), forgetting the orders used longest ago first.

## Filtering

`StreamFilter` holds conditions of the form `{field, operator, value, value2}`. All of them must hold; there
is no OR. A condition means exactly what it means in oms-core's search, which answers the snapshot:

| Operator | Meaning | Fields |
|---|---|---|
| EQ | Equal, upper and lower case included | All |
| LIKE | Contains, ignoring case | Text |
| GT, GTE, LT, LTE | Comparison | Numbers and times |
| BETWEEN | Both bounds included; either may be empty | Numbers and times |
| IN | One of the values in a list (SPEC-0175) | Enums |

`FilterFields` lists the fields and their operators. Any other filter ends the stream with the RSocket error
code `0x301`; other failures use `0x201`. `FilterCasesTest` runs the same cases as oms-core, from
`filters/filter-cases.json` in oms-contracts.

The fields a stream can be filtered on:

| | Orders | Executions |
|---|---|---|
| Text | `orderId`, `rootOrderId`, `parentOrderId`, `clOrdId`, `account`, `symbol`, `securityId` | `execId`, `orderId`, `rootOrderId`, `symbol`, `securityId`, `execType`, `lastMkt` |
| Number | `price`, `orderQty`, `cashOrderQty` | `lastQty`, `lastPx`, `cumQty`, `leavesQty`, `avgPx` |
| Time (ISO-8601) | `sendingTime`, `transactTime`, `expireTime` | `transactTime` |
| Enum | `side`, `ordType`, `state`, `cancelState` | `status` |

## Kafka

| Setting | Value |
|---|---|
| Topics | `streaming.kafka.topics.orders` = `${ORDER_TOPIC:oms_orders}`, `.executions` = `${EXECUTION_TOPIC:oms_executions}` |
| Group | `streaming-service-<8 hex digits>`, a new one at every start, reading from the end of the topics (`latest`) |
| Decoding | Values consumed as bytes, decoded by `AvroRecordDecoder` through the Schema Registry |
| Errors | `RecordErrorPolicy`: retry within the window, then dead-letter to `<topic>.oms-streaming-service.DLT`. An offset is committed only after its record was handled or dead-lettered. See [Kafka Error Policy and Dead Letters](../integrations/kafka-error-policy-and-dead-letters.md) |

`oms_executions` carries fills **as the venue reported them**, plus busts (ExecType H) and
corrections (ExecType G) since SPEC-0030. `ExecutionMessageMapper.statusOf` gives live records the
same status the execution search reports: a record naming another execution in `execRefId` is the
correcting execution and counts as APPLIED; otherwise H is BUSTED, G is CORRECTED, and anything else
APPLIED. The booking-oriented `oms_order_executions` is not streamed. See
[Transactional Outbox and Kafka Publishing](../oms-core/outbox-and-kafka-publishing.md).

**Several instances** can run on one Kafka (SPEC-0176). Every instance has its own consumer group and
therefore reads every event, so a subscriber can connect to any of them. `LivePositions` finds the end of
both topics at the start, and `/actuator/health/readiness` is up (`kafkaReading`) once the instance reads
from there.

The service needs Kafka. There is no mock mode: with `KAFKA_ENABLED=false` it refuses to start (SPEC-0119).

## Configuration

| Property / env | Default |
|---|---|
| `SERVER_PORT` | 8092 |
| `spring.rsocket.server.port` / transport / mapping-path | 7000 / websocket / `/trade-blotter/stream` |
| `KAFKA_BROKERS`, `SCHEMA_REGISTRY_URL` | localhost:9092, localhost:8081 |
| `OMS_CORE_URL` (`streaming.oms.base-url`) | http://localhost:8090 (compose: `http://oms-core:8090`) |
| `SUBSCRIBER_MAX_PENDING` (`streaming.subscriber.max-pending`) | 10000 |
| `LATE_VERSION_FILTER_MAX_ORDERS` | 100000 orders whose last version is remembered |
| `OMS_AUTH_ISSUER_URI`, `OMS_AUTH_JWK_SET_URI`, `OMS_AUTH_AUDIENCE` | As in oms-core |
| `OMS_SECURITY_ACCOUNTS_CLAIM` | `oms_accounts` |
| `KAFKA_RETRY_FOR` | PT2M |
| OTLP | as for every service. See [Observability](../operations/observability.md) |

`oms-streaming-service/.env` (committed) targets host-native runs. Compose overrides it.

## Contract with the UI

The UI's `streamedFields.json` lists the fields these DTOs carry, so the UI knows which blotter
columns live mode can fill. `StreamedFieldsTest` in this module fails if a listed field is missing
from the DTOs. See [OMS UI](oms-ui.md).

## Running

```bash
cd oms-streaming-service
./gradlew bootRun      # needs Kafka, Schema Registry, Keycloak, oms-core
./gradlew test
```

Deploy oms-core before this service: a snapshot of more than 500 rows needs its search by `id`
(SPEC-0173).

`EntitledStreamIntegrationTest` covers tokens and accounts, `TwoInstancesIntegrationTest` two instances on
one Kafka, and `KafkaEventStreamProviderTest` the order of snapshot and live events.
