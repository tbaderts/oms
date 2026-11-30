---
type: Capability
title: "Order Query"
description: "Reading orders, order trees, executions, event and command logs and entity metadata, from oms-core or the read-only query service on the replica."
tags: [query, read-model, api]
status: draft
updated: "2026-11-29T16:00:00Z"
maturity: "implemented"
commands: []
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/example/oms/api/QueryController.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/api/OrderQueryController.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/ExecutionQueryService.java"
---
# Order Query

## Summary

Clients and tools read the current state of orders and executions, an order's event log and the entity metadata.

## Actors

Admin UI, streaming service (snapshot), MCP server, operators.

## Behaviour

Reads use the same `orders` and `executions` tables the commands write (shared-table CQRS,
see [decision](../architecture/decisions/ADR-003-shared-table-cqrs.md)); the query side never mutates.

**Kinds of read.** One order and an order tree by root (SPEC-0021), order search, and the event and
command logs. Then fills: searched, or with their order.

**The query service.** Since SPEC-0021 the same query API is also served by a **read-only query
service**: oms-core in profile `query` on the archive replica, on port 8093.
- It cannot write: its database sessions are read-only.
- It reports replication lag in its health.
- It keeps orders archived from the primary.
- See [State Store](../architecture/concepts/state-store.md#read-only-query-service).

## Use cases

- [UC-007 Search and inspect orders](use-cases/UC-007-inspect-orders.md)

## Requirements

- [FR-018 Search orders with dynamic filters](functional-requirements/FR-018-search-orders.md)
- [FR-019 Describe entities for the UI](functional-requirements/FR-019-describe-entities.md)
- [FR-053 Read the event log of an order](functional-requirements/FR-053-read-order-history.md)
- [FR-054 Serve fills with the order as of each fill](functional-requirements/FR-054-serve-fills-with-order.md)

## Interfaces and domain

[Query API](../domain/interfaces/query-api.md), [REST Read API](../domain/interfaces/rest-read-api.md).

## Detailed specifications

- [Query Engine](../framework/query-engine.md) — how queries are answered: filters, paging, sorting, read services
- [State Store](../architecture/concepts/state-store.md) — the tables queries read
- [State-Query Store](../archive/state-query-store.md) — archived design of a separate read store; not built

## Known gaps

- The metamodel endpoint (`/api/v1/metamodel`) is still hand-written and outside the contracts. Every order and execution read is contracted since SPEC-0021 removed `/api/orders` ([Query API](../domain/interfaces/query-api.md)).
- oms-ui and the streaming service still read from oms-core, not from the read-only query service (SPEC-0021).
- No separate read-optimised store exists; the State-Query Store specification evaluates options only.

## Verification

`OrderSpecificationsIntegrationTest`, `ExecutionSearchIntegrationTest`, `ExecutionSpecificationsTest`, `OrderEventQueryIntegrationTest`, `OrderTreeQueryIntegrationTest`, `QueryProfileIntegrationTest`, `QueryServiceReplicaIntegrationTest`, `MetamodelServiceTest`. Conventions: [Testing Patterns](../delivery/testing.md).
