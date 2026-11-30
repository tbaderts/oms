---
aliases: [interfaces/rest-read-api]
type: Interface
title: "REST Read API"
description: "The one hand-written read endpoint left outside the contracts: the entity metamodel for UI columns and filters."
tags: [api, rest, read]
status: draft
updated: "2026-11-29T16:00:00Z"
covers: ["http:/api/v1/metamodel"]
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/example/oms/api/MetamodelController.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/service/MetamodelServiceTest.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/OrderTreeQueryIntegrationTest.java"
---
# REST Read API

The read-only endpoint in oms-core that is not part of the OpenAPI contracts:

| Endpoint | Returns |
|---|---|
| `GET /api/v1/metamodel`, `/{entityName}`, `/entities` | Field metadata of the entities, used by the UI to build columns and filters |

It describes UI columns, not orders, and reads no database, so it is served the same way by oms-core
and by the read-only query service (SPEC-0021). Known gap: it is hand-written, not generated from a
contract, unlike the [Command API](command-api.md) and [Query API](query-api.md). Capability:
[Order Query](../../capabilities/order-query.md).

Orders are no longer served here. The hidden `/api/orders`, `/api/orders/{id}` and
`/api/orders/orderId/{orderId}` were removed in SPEC-0021. One order is the contracted `getOrder`
operation of the [Query API](query-api.md#one-order-and-its-tree)
(`/api/query/orders/{orderId}`), and the list is `/api/query/search`.

Executions are no longer served here: `/api/executions` and `/api/executions/{id}` were removed
in SPEC-0070; stored fills are searched through the contracted execution search of the
[Query API](query-api.md#execution-search) (`/api/query/executions/search`).

An order's event log is no longer served here: it is the contracted `getOrderEvents` operation of
the [Query API](query-api.md) (`/api/query/orders/{orderId}/events`, SPEC-0035).
