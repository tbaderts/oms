---
aliases: [interfaces/query-api]
type: Interface
title: "Query API"
description: "The read API under /api/query: order search, one order and its tree, event and command logs, execution search, fills with their order, instruments, caller entitlements, and the operator views of outbox and dead letters, with filters, paging and access rules."
tags: [api, query, search, filters, entitlements, rest]
status: stable
updated: "2026-12-28T23:01:28Z"
covers: ["openapi:/search", "openapi:/orders/{orderId}", "openapi:/orders/{orderId}/tree", "openapi:/admin/outbox/summary", "openapi:/admin/outbox/messages", "openapi:/admin/outbox/messages/{id}", "openapi:/admin/dead-letters", "openapi:/admin/dead-letters/{topic}/records", "openapi:/orders/{orderId}/commands", "openapi:/orders/{orderId}/events", "openapi:/executions", "openapi:/executions/search", "openapi:/instruments", "openapi:/me", "http:/api/query"]
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-contracts/src/main/openapi/oms-query-api.yml"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/api/QueryController.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/config/SecurityConfig.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/api/InstrumentQueryController.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/api/OrderQueryController.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/api/ExecutionViewController.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ExecutionViewQueryIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderEventQueryIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderCommandQueryIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderTreeQueryIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/QueryProfileIntegrationTest.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OrderQueryService.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OrderSpecifications.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderSpecificationsIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/QueryEntitlementIntegrationTest.java"
relations:
  specifies:
    - /capabilities/order-query.md
    - /capabilities/event-sourcing-and-replay.md
    - /capabilities/failure-recovery.md
    - /capabilities/access-control.md
    - /capabilities/market-and-reference-data.md
  decidedBy: [ADR-003, ADR-007]
---
# Query API

The read API of the OMS, under `/api/query`. The contract is
`oms-contracts/src/main/openapi/oms-query-api.yml`. oms-core serves all of it; the read-only query service on
port 8093 serves all but the admin operations. How the answers are produced is on
[Query Engine](../../framework/query-engine.md).

## Operations

Every operation is a `GET`. All need a valid token.

| Path under `/api/query` | Operation | Returns |
|---|---|---|
| `/search` | `searchOrders` | A page of orders that match the filters |
| `/orders/{orderId}` | `getOrder` | One order |
| `/orders/{orderId}/tree` | `getOrderTree` | A root order and all orders under it |
| `/orders/{orderId}/events` | `getOrderEvents` | The event log of an order |
| `/orders/{orderId}/commands` | `getOrderCommands` | The command log of an order |
| `/executions/search` | `searchExecutions` | A page of executions that match the filters |
| `/executions` | `getExecutions` | Executions with their order as of the fill |
| `/instruments` | `getInstruments` | Which of the given symbols can be traded |
| `/me` | `getMe` | What the caller may do |
| `/admin/outbox/…`, `/admin/dead-letters…` | five operations | Outbox and dead letters, for operators |

## Filters, paging and sorting

Both searches take the same kind of parameters. Every parameter except `page`, `size` and `sort` is a filter.

| Parameter | Meaning |
|---|---|
| `field=value` | Equals; for text the exact value, case included |
| `field__like=text` | Contains, ignoring case |
| `field__gt`, `__gte`, `__lt`, `__lte` | Comparison of numbers and times |
| `field__between=a,b` | Range with both ends; either may be empty |
| `field__in=a,b` | One of the values, for enum fields |
| `page`, `size` | From 0; 1 to 500, default 50 |
| `sort=field,ASC;field,DESC` | Default `id,DESC`, the newest first |

All filters must match, also when one is given twice. Times are ISO-8601 instants. To read a large result in
full, page by `id`: `sort=id,DESC` with `id__lt=<last id read>`. The filter fields of an order, and what
happens to unknown fields and bad values, are on
[Query Engine](../../framework/query-engine.md#order-search).

## Order search

`GET /api/query/search` returns `OrderDto` objects with the page data. Fields worth knowing:

- **`eventVersion`** is the version of the order's latest event, the same number as `eventId` on `oms_orders`.
  A client that waits for its own change compares it with the `eventVersion` of its `CommandResult`. It is
  also what a later command sends as `expectedVersion` ([Command API](command-api.md#expected-and-produced-version)).
- **`leg`** is CLI for a client order and MKT for a market order. `rootOrderId` names the root of the tree, so
  `?rootOrderId=R` finds the whole tree. `placeQty` is what a client order has placed.
- **`pendingOrderQty` and `pendingPrice`** hold the values asked for while a replace is pending.
- **`avgPx`** is the average price over the fills; a client order's covers its market orders.

## One order and its tree

- `GET /api/query/orders/{orderId}` returns one order.
- `GET /api/query/orders/{orderId}/tree` returns the root and every order below it as a flat list, the root
  first and the rest in creation order. The client builds the hierarchy from `parentOrderId`. An order that is
  not a root returns only itself.

Both answer 404 `not-found` for an unknown order.

## Order event log

`GET /api/query/orders/{orderId}/events` returns the events of one order, oldest first. Each entry has the
version, the event type, the command, the order after the change, the changed fields and who caused it. The
fields are described on [Order Event](../model/order-event.md). With `execId`, only the entries about that
execution are returned.

If a newer build wrote an entry, the answer is 500 `unsupported-event-schema-version`. No partial data is
returned.

## Order command log

`GET /api/query/orders/{orderId}/commands` returns every command received for one order and what became of it,
oldest first. A command that was retried appears once per attempt. Operator redrives of the order's outbox
messages are in the list too. The fields are described on [Command Log](../model/command-log.md).

## Execution search

`GET /api/query/executions/search` searches the stored executions like `/search` searches orders.

| Kind | Filter fields |
|---|---|
| Text | `execId`, `orderId`, `rootOrderId`, `symbol`, `securityId`, `execType`, `lastMkt`, `lastCapacity` |
| Number | `id`, `lastQty`, `lastPx`, `cumQty`, `leavesQty`, `avgPx`, `orderVersion` |
| Time | `transactTime` |
| Enum | `status` (`APPLIED`, `BUSTED`, `CORRECTED`), `securityIdSource` |

Each `ExecutionDto` has these fields and `execRefId`, which names the execution that a correction replaces. It
has no order fields. Sorting by an unknown field answers 400. The execution blotter of oms-ui and the
streaming service use this search.

## Fills with their order

`GET /api/query/executions` returns executions from the
[order-execution projection](../model/order-execution-projection.md), each with its order as of that fill. It
is meant for booking and other downstream systems.

| Parameter | Meaning |
|---|---|
| `orderId`, `rootOrderId`, `account` | Equals |
| `transactTimeFrom`, `transactTimeTo` | From inclusive, to exclusive |
| `order` | `oldest` (default) or `newest` first |
| `limit` | 1 to 5000, default 1000; with `newest` it keeps the most recent |

## Tradable instruments

`GET /api/query/instruments?symbols=AAPL,F` returns the symbols among the given ones that a new order may name,
with their names. It takes 1 to 100 symbols of at most 64 characters. Unknown and inactive symbols are left
out. [Order Entry](../../ui/order-entry.md) uses it to mark symbols that oms-core would refuse.

## Caller entitlements

`GET /api/query/me` tells the caller what it may do, so that a client offers only that.

```json
{
  "user": "trader-1",
  "commandTypes": ["OrderCancelRequestCmd", "OrderCreateCmd", "OrderPlaceCmd", "OrderReplaceRequestCmd"],
  "admin": false
}
```

`commandTypes` comes from the same registry that the command API enforces. `admin` says whether the caller has
the role `oms-ops`. A caller without any OMS role gets an empty list, not an error. oms-ui shows its tabs by
this answer.

## Who may read what

Every call needs a bearer token, as for the [Command API](command-api.md#authentication). Any authenticated
caller may read, limited to the accounts in its token claim `oms_accounts`.

- `*` means all accounts. No claim means none, and the reader sees nothing.
- Searches return only the reader's rows, and `totalElements` counts only those. An `account` filter cannot
  widen this.
- Another account's order answers 404, like an unknown one. For the event and command log of an unknown order,
  a reader of all accounts gets an empty list instead.
- Instruments are not account data and are not limited.
- The admin operations need the role `oms-ops`; others get 403 `forbidden`.

## Operations: outbox and dead letters

Read-only views for operators, shown in the Outbox and Dead letters tabs of oms-ui. The actions are on
[Command API](command-api.md#redrive-operator-actions).

| Path under `/api/query/admin` | Returns |
|---|---|
| `/outbox/summary` | Counts by state, the age of the oldest waiting message, `maxAttempts` |
| `/outbox/messages?state&page&size` | Messages, oldest first; `size` 1 to 200, default 50 |
| `/outbox/messages/{id}` | One message; its payload as JSON, when it carries one |
| `/dead-letters` | The topics that end in `.DLT`, with their record counts |
| `/dead-letters/{topic}/records?limit` | The latest records, newest first; `limit` 1 to 500, default 50 |

| Outbox state | Meaning |
|---|---|
| `PENDING` | Being sent or retried |
| `STUCK` | Parked after it was dead-lettered; waits for a redrive |
| `HELD` | Waits behind a stuck message of the same topic and key |

Dead letters show the original position, the exception and the decoded value. Reading them consumes nothing. If
Kafka does not answer, the views return 503 within 10 s.

## Served by the read-only query service

The query service answers from the replica with the same code. Its data is behind by the replication lag, and it
still has the orders that retention has removed from oms-core. It has no admin operations. See
[CQRS](../../framework/cqrs.md#read-only-query-service).

## Related

- [Order Query](../../capabilities/order-query.md), [Real-time Streaming](../../capabilities/real-time-streaming.md)
- [REST Read API](rest-read-api.md) for the entity metadata
