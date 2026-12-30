---
aliases: [interfaces/rest-read-api]
type: Interface
title: "REST Read API"
description: "The metamodel endpoint GET /api/v1/metamodel: field names, types and filter operations of the entities, from which oms-ui builds table columns and filters; the one read endpoint outside the OpenAPI contracts."
tags: [api, rest, metamodel, filters]
status: stable
updated: "2026-12-28T22:52:13Z"
covers: ["http:/api/v1/metamodel"]
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/api/MetamodelController.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/MetamodelServiceTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderTreeQueryIntegrationTest.java"
relations:
  specifies: [/capabilities/order-query.md]
---
# REST Read API

oms-core has one read endpoint outside the OpenAPI contracts: the metamodel, which describes the entities'
fields. oms-ui builds its table columns and filters from it.

| Endpoint | Returns |
|---|---|
| `GET /api/v1/metamodel` | The metadata of all entities |
| `GET /api/v1/metamodel/{entityName}` | The fields of one entity, with their type and the filter operations they allow |
| `GET /api/v1/metamodel/entities` | The names of the entities |

It describes fields, not orders, and reads no database. oms-core and the read-only query service both serve
it, and it needs a valid token like every other read.

Orders, executions, events and logs are read through the [Query API](query-api.md).

## Known gaps

The endpoint is written by hand and not generated from a contract, unlike the [Command API](command-api.md) and
the [Query API](query-api.md).
