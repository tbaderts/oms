---
type: Specification
title: "Query Engine"
description: "How oms-core answers queries: dynamic filters translated into JPA Specifications on the orders table, paging and sorting, the read services behind the Query API, and the rules a new query follows."
tags: [query, cqrs, jpa, specification, framework]
status: draft
updated: "2026-12-28T11:47:37Z"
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
---
# Query Engine

The read side of the OMS. Commands and queries have separate APIs and models (policy P-09), but
both use the same tables: there is no separate read store
([ADR-003](../architecture/decisions/ADR-003-shared-table-cqrs.md)). A query therefore sees every
committed change at once. The interfaces are documented on the [Query API](../domain/interfaces/query-api.md)
and [REST Read API](../domain/interfaces/rest-read-api.md) pages; this page is about how they are
answered.

## Order search

`GET /api/query/search` (`QueryController`, generated `SearchApi`) → `OrderQueryService.search` →
`OrderRepository.findAll(Specification, Pageable)`.

- **Filters** are query parameters named `<field>` or `<field>__<op>`. `OrderSpecifications.dynamic`
  turns each into a JPA predicate and ANDs them:

  | Field kind | Fields (examples) | Operations |
  |---|---|---|
  | Text | `orderId`, `clOrdId`, `symbol`, `account`, … | `eq` (default, exact), `like` (contains, ignoring case) |
  | Number | `id`, `price`, `orderQty`, `cashOrderQty` | `eq`, `gt`, `gte`, `lt`, `lte`, `between` (`a,b`, `a,` or `,b`) |
  | Time | `sendingTime`, `transactTime`, … | `eq`, `gt`, `gte`, `lt`, `lte`, `between` |
  | Enum | `side`, `ordType`, `state`, `cancelState` | `eq`, `in` (one of `a,b,c`, SPEC-0175) |

  An unknown field is logged and ignored. An unparseable number or time is ignored rather than
  failing the query.
- **What a condition means (SPEC-0170)** is in `FilterPredicates`, for orders and executions alike:
  - A repeated parameter is several conditions: `symbol__like=A&symbol__like=B` finds the symbols that
    contain both (`SearchFilters` reads every value).
  - `like` takes its text literally: `%` and `_` in it are characters, except one `%` at each end,
    which is dropped.
  - Times compare in **milliseconds**, which is what the Kafka messages carry, while the tables hold
    microseconds. `eq` finds the whole millisecond and `gt` starts after it. The predicate is a range on
    the column, so an index still serves it.
  - `in` is for enum fields only. An unknown value in its list is logged and matches nothing, while the others still
    apply, so a list without any known value finds no row.
  - A row without a value never matches a condition on that field.
- **The live filter answers alike.** oms-streaming-service applies a subscription's filter to each live
  event ([Real-time Streaming](../capabilities/real-time-streaming.md#what-a-stream-filters-on-spec-0170)).
  `filters/filter-cases.json`, a test fixture of oms-contracts, holds the cases, the filterable fields
  and their operators. `FilterCasesIntegrationTest` runs them on PostgreSQL and `FilterCasesTest` in the
  streaming service. A change of what a condition means starts there.
- **Paging.** `page` (from 0) and `size` (1 to 500, default 50).
- **Reading a large result (SPEC-0173).** Pages by number shift when a row enters or leaves the result between two
  requests, so a row can be missed or read twice. To read every row once, keep `sort=id,DESC` and `page=0`, and ask
  for the rows after the last one read with `id__lt=<its id>`. `totalElements` then counts the rows still to come. Both
  searches know the filter `id` (numeric), within the reader's entitlement; the stream does not.
  A search reads its rows and its count in one transaction at repeatable read, so a row that leaves between the two
  statements does not make a full page look like the last one (`SearchConsistencyIntegrationTest`).
- **Sorting.** `sort=field,dir;field,dir`. Without it, newest first by database id.
- **Version.** Each result carries `eventVersion`, the order's `txNr`, read in the same row as the
  state. A client that needs to see its own change waits until search returns the order at the
  version its command result named (read-your-writes, SPEC-0050).

## Entitlements

Every order and execution read answers only for the accounts the reader is entitled to (SPEC-0105,
policy P-16).

- **Where the accounts come from.** The validated token's `oms_accounts` claim
  (`oms.security.entitlements.accounts-claim`), read by `AccountEntitlementResolver`. It may be a
  list or a single string; values are trimmed and blanks dropped. `*` anywhere means every account.
  No claim, or an empty one, means no account at all: deny by default. Only the verified
  authentication is read, so the claim cannot be spoofed by the request.
- **Filtering in SQL.** `AccountEntitlementSpecifications` turns the entitlement into a predicate
  that is ANDed onto the query's own, so pages and `totalElements` count only entitled rows:
  - orders and the order-execution projection: `account IN (…)`;
  - stored fills (`executions` has no account column): `orderId IN (select orderId from orders
    where account IN (…))`. MKT legs carry their client order's account.

  An order with a null account never matches `IN`, so only all-accounts readers see it.
- **The `account` filter** is intersected with the entitlement: `?account=A2` for a reader of `A1`
  is an empty page, not an error.
- **Single-order reads.** `/orders/{id}` and `/tree` answer 404 for another account's order exactly
  as for an unknown one; a tree omits nodes of accounts the reader may not see. On `/events` and
  `/commands` a reader that is not entitled to every account gets the same 404 for an unknown or
  unentitled order; an all-accounts reader keeps the empty array for an unknown order, so ops and
  scripts still see command-log rows of refused commands for orders that never existed.
- **Same rule on both instances.** The controllers and services are shared, so the read-only query
  service applies it too, archived orders included.
- **Cost.** There is no `(account, id)` index; a restricted search walks the default `id DESC` order
  and filters. A watch item in the
  [technical-debt register](../architecture/technical-debt/technical-debt-register.md) says when to
  add one.

## Other reads

| Read | Endpoint | Served by |
|---|---|---|
| One order | `GET /api/query/orders/{orderId}` | `OrderQueryController` → `OrderQueryService.findOrder` (`orders`; 404 when unknown or not entitled; SPEC-0021, SPEC-0105) |
| An order tree by root | `GET /api/query/orders/{orderId}/tree` | `OrderQueryController` → `OrderQueryService.findTree`: the root, then every order with that `rootOrderId` by id (SPEC-0021) |
| An order's event log | `GET /api/query/orders/{orderId}/events` | `OrderQueryController` → `OrderEventReadService` (`order_events`) |
| An order's command log | `GET /api/query/orders/{orderId}/commands` | `OrderQueryController` → `CommandLogReadService` (`command_log`) |
| Stored fills, searched like orders | `GET /api/query/executions/search` | `ExecutionViewController` → `ExecutionQueryService` with `ExecutionSpecifications` (`executions`; SPEC-0070) |
| Fills with their order | `GET /api/query/executions` | `ExecutionViewController` → `OrderExecutionProjectionQueryService` (`order_execution_projection`) |
| Tradable instruments among given symbols | `GET /api/query/instruments?symbols=…` | `InstrumentQueryController` → `ReferenceDataService.activeInstruments` (`instrument`; active rows, sorted by symbol; no entitlement filter; SPEC-0123) |
| Field metadata | `GET /api/v1/metamodel` | `MetamodelService`, for the UI's columns and filters |

## Adding a query

1. Add the operation to `oms-contracts/src/main/openapi/oms-query-api.yml` and regenerate
   ([Contract-first Code Generation](../architecture/patterns/contract-first-codegen.md)).
2. Implement the generated interface in a controller in `oms-core/.../api`, delegating to a
   read-only (`@Transactional(readOnly = true)`) service in `.../service`.
3. Read through a repository or a projection table. Never call command processors or change state
   from a query.
   - Apply the reader's entitlement: the controller passes `AccountEntitlementResolver.current()` to
     the service, which ANDs `AccountEntitlementSpecifications` onto its query (SPEC-0105). A new
     read of orders or fills that skips it leaks other accounts' data.
4. Prove it with an integration test against PostgreSQL (see
   [Testing](../delivery/testing.md)), as `OrderSpecificationsIntegrationTest` does for filters.
5. **It must run read-only.** The query service runs every query on a read-only session (below).
   A query that writes, even a Hibernate flush, fails there with SQLSTATE 25006.
   - Add the new path to `QueryProfileIntegrationTest#queryApiMatchesDefaultProfile`, which compares
     every query operation between the two profiles.

## Where queries run

Every query operation runs in two places, with the same code and the same answers on the same data:
- **oms-core**, against the primary database;
- **the read-only query service** (SPEC-0021, compose service `oms-query` on 8093), against the
  archive replica.
  - It sees changes after the replication lag.
  - It also keeps orders archived from the primary (SPEC-0052).
  - See [State Store](../architecture/concepts/state-store.md#read-only-query-service).

The admin views (`/api/query/admin/**`) read the outbox and Kafka, so oms-core serves them alone.

## Not built

- **Reads from oms-ui and the streaming service.** They still go to oms-core; routing them to the
  query service is a separate decision.
- **The event log's `version` filter** from the target architecture.
- **A separate read store.** The one designed earlier, fed by replication, is archived:
  State-Query Store (removed in SPEC-0117; see git history).
