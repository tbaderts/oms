---
type: system
title: Query API, Metamodel and Projections
description: The read side of oms-core. Covers dynamic order and execution search through JPA specifications and a field__op filter syntax, the order event and command history endpoints, the execution view backed by the order-execution projection, the metamodel API that drives UI filters, and how projections are maintained and rebuilt.
tags: [oms-core, query, cqrs, jpa-specifications, metamodel, projections, read-model]
verified:
  - by: openwiki/0.5.1
    at: 2026-11-28T15:24:01.330Z
sources:
  - id: openwiki-source-3be3c58ab6e59899766dd889
    resource: repo://oms-core/src/main/java/org/example/oms/api/ExecutionViewController.java
  - id: openwiki-source-ba506599c842979e16a55e41
    resource: repo://oms-core/src/main/java/org/example/oms/api/MetamodelController.java
  - id: openwiki-source-071813a97676678ce40af6f4
    resource: repo://oms-core/src/main/java/org/example/oms/api/QueryController.java
  - id: openwiki-source-57c4c3868478ba3183ea39da
    resource: repo://oms-core/src/main/java/org/example/oms/projection/OrderExecutionProjection.java
  - id: openwiki-source-4448d1180dba8ac566dd9c59
    resource: repo://oms-core/src/main/java/org/example/oms/projection/Projection.java
  - id: openwiki-source-9a43060b609166f03cc0698b
    resource: repo://oms-core/src/main/java/org/example/oms/projection/ProjectionRebuilder.java
  - id: openwiki-source-e8684e328b03e679ee157b77
    resource: repo://oms-core/src/main/java/org/example/oms/projection/ProjectionsEndpoint.java
  - id: openwiki-source-369346f3a46799fa7f5905ed
    resource: repo://oms-core/src/main/java/org/example/oms/service/execution/tasks/ProjectTask.java
  - id: openwiki-source-161df76ae2d5be91baf3bcab
    resource: repo://oms-core/src/main/java/org/example/oms/service/ExecutionSpecifications.java
  - id: openwiki-source-f7cfd3c42555176bd21ad958
    resource: repo://oms-core/src/main/java/org/example/oms/service/MetamodelService.java
  - id: openwiki-source-1a00610ef14d6d67f4e0a14d
    resource: repo://oms-core/src/main/java/org/example/oms/service/OrderQueryService.java
  - id: openwiki-source-077eb427cd6798dceec4bf1a
    resource: repo://oms-core/src/main/java/org/example/oms/service/OrderSpecifications.java
generated: { by: "claude-code", at: "2026-11-28T15:24:01.330Z" }
---

# Query API, Metamodel and Projections

Reads in oms-core use separate APIs and DTOs from commands. The read models are:

- The `orders` and `executions` tables, which commands also write.
- One **projection** table, `order_execution_projection`.

There is no separate read database. The [archive replica](persistence-and-archiving.md) holds the
full history but is not used for queries.

Response DTOs are generated from `oms-contracts/src/main/openapi/oms-query-api.yml` into
`org.example.common.model.query`. oms-core implements the generated `SearchApi`, `ExecutionsApi`,
order/event and `AdminApi` interfaces under the base path **`/api/query`**.

## Endpoints

| Endpoint | Controller | Returns |
|---|---|---|
| `GET /api/query/search` | `QueryController` | Paged orders matching dynamic filters, each with its `eventVersion` |
| `GET /api/query/orders/{orderId}/events[?execId=]` | `OrderEventController` | The order's event log in version order. See [Event Log](event-log-and-versioning.md) |
| `GET /api/query/orders/{orderId}/commands` | `OrderEventController` | The order's command log |
| `GET /api/query/executions` | `ExecutionViewController` | Fills with the order as of each fill, from the projection (for booking and downstream systems) |
| `GET /api/query/executions/search` | `ExecutionViewController` | Stored fills, searched like orders (SPEC-0070) |
| `GET /api/query/admin/...` | `AdminController` | Outbox and dead-letter inspection. See [Kafka Error Policy and Dead Letters](../integrations/kafka-error-policy-and-dead-letters.md) |
| `GET /api/v1/metamodel`, `/api/v1/metamodel/{entity}`, `/api/v1/metamodel/entities` | `MetamodelController` | Field metadata for UI filter builders |
| `GET /api/orders`, `/api/orders/{id}`, `/api/orders/orderId/{orderId}` | `OrderController` | Simple order reads outside the generated query API |

## Dynamic search language

`/search` and `/executions/search` share one filter syntax, implemented by `OrderSpecifications` and
`ExecutionSpecifications`. Every query parameter except `page`, `size` and `sort` is a filter.

- `field=value` means **equals**.
- `field__op=value` applies `op`, one of `like`, `gt`, `gte`, `lt`, `lte` or `between`. `between`
  takes `a,b`, and either side may be empty.

Each field type supports a fixed set of operations:

| Field type | Order fields | Operations |
|---|---|---|
| String | `orderId`, `rootOrderId`, `parentOrderId`, `clOrdId`, `account`, `symbol`, `securityId` | eq, like (case-insensitive) |
| Numeric | `price`, `orderQty`, `cashOrderQty` | eq, gt, gte, lt, lte, between |
| Date-time | `sendingTime`, `transactTime`, `expireTime`, and the SLA stamps `orderReceivedTime`, `ackTime`, `marketSendTime`, `marketAckTime` | eq, gt, gte, lt, lte, between |
| Enum | `side`, `ordType`, `state`, `cancelState` | eq |

Some inputs are ignored rather than rejected:

- **Unknown fields** are ignored, with a WARN log.
- **Blank values** are ignored.
- On executions, a malformed number or time is ignored too. An enum value that does not exist
  matches nothing.

Paging uses a default `size` of 50 and a maximum of 500. Larger or invalid sizes fall back to 50.
`sort` is `field[,asc|desc]`. Separate several sort fields with `;`. Without `sort`, results are
ordered by `id` descending, newest first.

Examples:

```http
GET /api/query/search?symbol=AAPL&state=LIVE&orderQty__gte=100&sort=transactTime,desc&size=20
GET /api/query/search?transactTime__between=2026-11-01T00:00:00Z,
GET /api/query/executions/search?orderId=ORD-123
```

`tools/api-templates/*.http` and `oms-core/rest.http` hold runnable examples.

**Version on every row.** Each order in a search result carries `eventVersion`, the order row's own
`txNr`. The appender writes it in the same transaction as the state, so the version always belongs to
the state on the page. The streaming service relies on this: it drops live events at or below the
snapshot's version without ever discarding a newer state. Clients send the same number back as
`expectedVersion`. See [Command Intake and Dispatch](command-processing.md).

## Metamodel API

`MetamodelService` reflects over the `Order` and `Execution` entity classes. For each field it
describes:

- the field's type;
- which filter operations apply;
- the enum values, where the field is an enum;
- UI hints.

The UI builds its blotter columns and filter controls from this, instead of hard-coding them. See
[OMS UI](../services/oms-ui.md). Results are served as `EntityMetadataDto`, `FieldMetadataDto` and
`EnumValueDto` (`api/metamodel`).

## Projections

A **projection** (`projection/Projection`, SPEC-0020) is a read model derived **inside the command
transaction**. It is therefore consistent with the order by construction.

- `ProjectTask` (order 700) is the last task of the fill pipeline. It runs every projection bean with
  a `ProjectionContext`: the order after the change, the fill, the event version, the command, and
  the staging time.
- A projection returns rows to upsert and messages to stage. Messages go through
  `OrderEventAppender.stageMessage` into the outbox as `PROJECTION` rows. See
  [Transactional Outbox](outbox-and-kafka-publishing.md).
- **Naming rule (SPEC-0045).** A projection's name is its subject, such as `order_execution`. Its
  table is `<name>_projection`.

### `order_execution`

`OrderExecutionProjection` writes one row per applied fill with the order as of that fill. It stages
the `OrderExecution` Avro record of the same content to `oms_order_executions`. Both come from one
record built by `OrderExecutionMessageMapper`, so the row and the published message cannot
disagree. `/api/query/executions` reads these rows, filtered by `orderId`, `rootOrderId`, `account`
and a `transactTime` range.

Busts and corrections are published as additional `OrderExecution` records with ExecType H or G by
`OrderEventAppender.appendExecutionLifecycleEvent`, not by the projection.

### Rebuild

`ProjectionRebuilder` rebuilds a projection from the log. For every applied fill, it re-runs the
projection from the fill event's order snapshot and the matching `executions` row:

- Fills are matched to events by `order_events.exec_id`. A fill event without one fails the rebuild
  rather than guessing.
- Rows are upserted in place, keeping their ids, so the archive replica receives updates rather than
  deletes and inserts.
- Rows that no fill reproduced are deleted.
- It runs in one transaction that **locks the projection table**, so concurrent fills wait.
- It publishes nothing: the projection's messages are discarded.

Trigger it with the actuator endpoint:

```http
POST /actuator/projections/order_execution/rebuild
```

Management endpoints have no authentication today. That was accepted at proposal approval.

## Tests

In `oms-core/src/test/java/org/example/oms/integration`:

- Search: `OrderSpecificationsIntegrationTest`, `QuerySearchVersionIntegrationTest`,
  `ExecutionSearchIntegrationTest`.
- Execution views: `ExecutionViewQueryIntegrationTest`, `ExecutionBlotterIntegrationTest`.
- History endpoints: `OrderEventQueryIntegrationTest`.
- Projections: `ProjectionIntegrationTest`, `ProjectionRebuildIntegrationTest`,
  `ProjectionSchemaEvolutionIntegrationTest`.

The contract test `ExecutionViewContractTest` lives in oms-contracts.
