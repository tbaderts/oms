---
type: Capability
title: "Order Query"
description: "Finding and reading orders and executions: search with filters, one order or its tree, its history, its commands and its fills."
tags: [query, search, find-orders, order-status, filter, history, fills]
status: stable
updated: "2026-12-29T00:43:05Z"
maturity: "implemented"
commands: []
features: ["openapi:/search", "openapi:/orders/{orderId}", "openapi:/orders/{orderId}/tree", "openapi:/orders/{orderId}/events", "openapi:/orders/{orderId}/commands", "openapi:/executions", "openapi:/executions/search", "http:/api/v1/metamodel", "http:/api/v1/metamodel/{entityName}", "http:/api/v1/metamodel/entities"]
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/api/QueryController.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/api/OrderQueryController.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/api/ExecutionViewController.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OrderQueryService.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/ExecutionQueryService.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderSpecificationsIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ExecutionSearchIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderTreeQueryIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderCommandQueryIntegrationTest.java"
---
# Order Query

Clients read orders and executions over the query API. A reader gets only the accounts it is entitled to.

## What can be read about orders and executions

| Question | Read |
|---|---|
| Which orders match these conditions? | order search, with filters, sorting and paging |
| What is the state of this order? | one order, with its version and its notices |
| Which market orders does this client order have? | the order tree |
| What happened to it, and who did it? | its events |
| What was sent for it, and what was refused? | its command log |
| Which fills match these conditions? | execution search |
| What did the order look like after each fill? | fills with their order |
| Which fields and filters are there? | the metamodel, used by the UI |

- **Reads are up to date.** They use the tables the commands write, so an applied command is visible at once.
- **Archived orders** are read from the read-only query service on the replica, with the same API
  ([History Retention and Archive](retention-and-archive.md)).

## Actors and use cases of order query

- [UC-007 Search and inspect orders](use-cases/UC-007-inspect-orders.md): [Trader](actors/trader.md), [Operations User](actors/operations-user.md)
- [UC-008 Audit and replay an order's history](use-cases/UC-008-audit-order-history.md): [Operations User](actors/operations-user.md), [Developer](actors/developer.md)

## Requirements of order query

- [FR-018 Search orders with dynamic filters](functional-requirements/FR-018-search-orders.md)
- [FR-076 Read an order and its tree](functional-requirements/FR-076-read-an-order-and-its-tree.md)
- [FR-053 Read the event log of an order](functional-requirements/FR-053-read-order-history.md)
- [FR-078 Read the command log of an order](functional-requirements/FR-078-read-the-command-log-of-an-order.md)
- [FR-077 Search executions](functional-requirements/FR-077-search-executions.md)
- [FR-054 Serve fills with the order as of each fill](functional-requirements/FR-054-serve-fills-with-order.md)
- [FR-079 Keep notices on an order](functional-requirements/FR-079-keep-notices-on-an-order.md)
- [FR-019 Describe entities for the UI](functional-requirements/FR-019-describe-entities.md)

## Interfaces and details of order query

- [Query API](../domain/interfaces/query-api.md)
- [Query Engine](../framework/query-engine.md): filters, paging and sorting
- [CQRS](../framework/cqrs.md): how reads and writes are separated
- [State Store](../architecture/concepts/state-store.md): the tables

## Known gaps of order query

- **A filter with an unreadable value is ignored, not refused:** `state` with a mistyped value
  returns every order (TD-40). In a list (`state__in`) an unknown value matches nothing
  ([FR-018](functional-requirements/FR-018-search-orders.md)).
- Later pages of the order search by page number have no test.
- The metamodel endpoint is written by hand, outside the API contracts (TD-29).
- The UI and the streaming service read from oms-core only, so they do not show archived orders.
