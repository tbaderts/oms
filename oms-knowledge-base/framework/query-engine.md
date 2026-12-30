---
type: Specification
title: "Query Engine"
description: "How oms-core answers searches: filter parameters turned into JPA Specifications, paging and sorting, account entitlements in SQL, the service behind each read, and how to add a query."
tags: [query, filters, jpa, specification, entitlements, paging]
status: stable
updated: "2026-12-28T23:22:21Z"
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OrderQueryService.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OrderSpecifications.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/FilterPredicates.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/api/SearchFilters.java"
  - resource: "repo:oms-contracts/src/testFixtures/resources/filters/filter-cases.json"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/FilterCasesIntegrationTest.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/api/QueryController.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/api/OrderQueryController.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/api/ExecutionViewController.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/api/InstrumentQueryController.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderSpecificationsIntegrationTest.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/security/AccountEntitlementResolver.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/security/AccountEntitlementSpecifications.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/QueryEntitlementIntegrationTest.java"
relations:
  specifies: [/capabilities/order-query.md]
  decidedBy: [ADR-003]
---
# Query Engine

This page explains how the read side turns a request into SQL. What each operation accepts and returns is on
[Query API](../domain/interfaces/query-api.md); why commands and queries share tables is on [CQRS](cqrs.md).

## Order search

`GET /api/query/search` goes from `QueryController` to `OrderQueryService.search`, which queries `orders` with
a JPA Specification. `OrderSpecifications.dynamic` turns each filter parameter into one predicate and joins
them with AND.

| Field kind | Fields | Operations |
|---|---|---|
| Text | `orderId`, `rootOrderId`, `parentOrderId`, `clOrdId`, `account`, `symbol`, `securityId` | equals, `like` |
| Number | `id`, `price`, `orderQty`, `cashOrderQty` | equals, `gt`, `gte`, `lt`, `lte`, `between` |
| Time | `sendingTime`, `transactTime`, `expireTime`, `orderReceivedTime`, `ackTime`, `marketSendTime`, `marketAckTime` | equals, `gt`, `gte`, `lt`, `lte`, `between` |
| Enum | `side`, `ordType`, `state`, `cancelState` | equals, `in` |

A parameter is `<field>` for equals and `<field>__<operation>` otherwise, for example `state__in=NEW,LIVE`. The
execution search works the same way on `executions`, with `ExecutionQueryService` and
`ExecutionSpecifications`.

## What a filter means

`FilterPredicates` defines the meaning of text, number and time filters for both searches.

- **Repeated parameter.** Each value is a condition of its own: `symbol__like=A&symbol__like=B` finds symbols
  that contain both.
- **`like`** finds the text anywhere and ignores case. `%` and `_` are ordinary characters, except one `%` at
  each end, which is dropped.
- **Times** compare in milliseconds, as the Kafka messages carry them. The predicate is a range on the column,
  so an index still serves it.
- **`between`** takes `a,b`; either side may be empty.
- **No value.** A row without a value never matches a condition on that field.
- **Bad input.** An unknown field, a blank value and an unreadable number or time are ignored, not refused. An
  unknown operation is read as equals. An unknown value in an `in` list matches nothing.

The streaming service applies the same filters to live events. The shared cases are in
`oms-contracts/src/testFixtures/resources/filters/filter-cases.json`. `FilterCasesIntegrationTest` runs them on
PostgreSQL and `FilterCasesTest` in the streaming service. A change of meaning starts there.

## Paging and sorting

Both searches take `page` (from 0), `size` (1 to 500, default 50) and `sort=field,dir;field,dir`. Without
`sort`, the newest row by database id comes first.

- **Consistent page.** The rows and the total are read in one snapshot, so they agree
  (`SearchConsistencyIntegrationTest`).
- **Large results.** Page numbers shift when rows arrive or leave. To read every row once, keep `sort=id,DESC`
  and `page=0`, and ask for the next rows with `id__lt=<last id read>`.

## Entitlements

Every order and execution read returns only rows of accounts the reader may see (policy P-16).

- **Source.** `AccountEntitlementResolver` reads the claim `oms_accounts` of the validated token
  (`oms.security.entitlements.accounts-claim`). `*` means every account. No claim means no account.
- **In SQL.** `AccountEntitlementSpecifications` adds the accounts to the query, so pages and totals count only
  what the reader may see. `executions` has no account column, so its searches go through the order.
- **No account on the order.** Only a reader of all accounts sees it.
- **Account filter.** It narrows the entitlement and cannot widen it: a foreign account gives an empty page.
- **Single orders.** Another account's order answers 404, like an unknown one. A tree leaves out orders the
  reader may not see.
- **Cost.** There is no index on `(account, id)`. The
  [technical-debt register](../architecture/technical-debt/technical-debt-register.md) says when to add one.

## Services behind the reads

Which service and table answer each operation.

| Read | Path under `/api/query` | Service | Table |
|---|---|---|---|
| Order search | `/search` | `OrderQueryService` | `orders` |
| One order, order tree | `/orders/{orderId}`, `/orders/{orderId}/tree` | `OrderQueryService` | `orders` |
| Event log of an order | `/orders/{orderId}/events` | `OrderEventReadService` | `order_events` |
| Command log of an order | `/orders/{orderId}/commands` | `CommandLogReadService` | `command_log` |
| Execution search | `/executions/search` | `ExecutionQueryService` | `executions` |
| Executions with their order | `/executions` | `OrderExecutionProjectionQueryService` | `order_execution_projection` |
| Tradable instruments | `/instruments` | `ReferenceDataService` | `instrument` |
| Caller entitlements | `/me` | `CommandAuthorizer` | none |
| Outbox views | `/admin/outbox/**` | `OutboxInspector` | `outbox` |
| Dead-letter views | `/admin/dead-letters/**` | `DeadLetterReader` | Kafka |

The entity metadata for UI columns is a separate endpoint: [REST Read API](../domain/interfaces/rest-read-api.md).

## Adding a query

1. Add the operation to `oms-contracts/src/main/openapi/oms-query-api.yml` and regenerate
   ([Contract-first Code Generation](../architecture/patterns/contract-first-codegen.md)).
2. Implement the generated interface in a controller that calls a service with
   `@Transactional(readOnly = true)`.
3. Pass `AccountEntitlementResolver.current()` to the service and add `AccountEntitlementSpecifications` to the
   query. A read of orders or executions without it leaks other accounts' data.
4. Never call a command processor or write. The query service runs on read-only sessions, where any write
   fails.
5. Test it against PostgreSQL, and add its path to `QueryProfileIntegrationTest`, which compares oms-core with
   the query service.

## Known gaps

- With `eq`, an enum value that does not exist is ignored by the order search, which then returns every order.
  The execution search returns nothing.
- The order search does not check the sort field and adds no tie-breaker, so rows with equal sort values can
  change places between pages. The execution search answers 400 for an unknown field and breaks ties by `id`.
