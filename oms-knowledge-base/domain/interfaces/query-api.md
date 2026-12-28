---
aliases: [interfaces/query-api]
type: Interface
title: "Query API"
description: "The contract-first query API: order search, one order and its tree, event and command logs, executions, tradable instruments, and admin views; served by oms-core and the read-only query service."
tags: [api, query, search]
status: draft
updated: "2026-12-27T17:09:27Z"
covers: ["openapi:/search", "openapi:/orders/{orderId}", "openapi:/orders/{orderId}/tree", "openapi:/admin/outbox/summary", "openapi:/admin/outbox/messages", "openapi:/admin/outbox/messages/{id}", "openapi:/admin/dead-letters", "openapi:/admin/dead-letters/{topic}/records", "openapi:/orders/{orderId}/commands", "openapi:/orders/{orderId}/events", "openapi:/executions", "openapi:/executions/search", "openapi:/instruments", "openapi:/me", "http:/api/query"]
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-contracts/src/main/openapi/oms-query-api.yml"
  - resource: "repo:oms-core/src/main/java/org/example/oms/api/QueryController.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/config/SecurityConfig.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/api/InstrumentQueryController.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/api/OrderQueryController.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/api/ExecutionViewController.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/ExecutionViewQueryIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/OrderEventQueryIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/OrderCommandQueryIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/OrderTreeQueryIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/QueryProfileIntegrationTest.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/OrderQueryService.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/OrderSpecifications.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/OrderSpecificationsIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/QueryEntitlementIntegrationTest.java"
---
# Query API

Defined in `oms-query-api.yml` as `/search`; implemented by `QueryController` (generated
`SearchApi`) under `/api/query`. Filters are translated into JPA Specifications by
`OrderSpecifications` (equality, `like`, ranges); malformed numbers and times are ignored rather
than failing the query. Results are paginated.

Since 3.5.0 (SPEC-0170), in both searches: a **repeated filter parameter** is several conditions and all apply
(before, only one of them did); `like` takes `%` and `_` in its text literally, apart from one `%` at each end; and
times compare in milliseconds. See [Query Engine](../../framework/query-engine.md#order-search).

Since 3.6.0 (SPEC-0173) both searches filter on the numeric `id`, so that a client can read a large result without
missing or repeating rows: `sort=id,DESC` with `id__lt=<the last id read>` instead of the next page number.

Since 3.7.0 (SPEC-0175) both searches take **a list of values** for an enum field: `state__in=NEW,UNACK,LIVE` finds the
orders in one of these states. An unknown value in the list matches nothing; the others still apply. Before 3.7.0 the
order search ignored such a parameter and returned every order. The metamodel names `in` among the field's
`filterOperations`, which is how the UI knows that it may offer it.

Since 2.9.0 (SPEC-0022) each `OrderDto` also carries `avgPx`, the order's fill-weighted average price
(a client order's over its market orders' fills), and `leg` and `placeQty` are filled in: `leg` CLI
or MKT, `placeQty` on client orders. A root order now names itself as `rootOrderId`, so
`/search?rootOrderId=R` returns R with its tree.

Since 2.10.0 (SPEC-0023) each `OrderDto` also carries `pendingOrderQty` and `pendingPrice`: the values
a pending replace asks for while cancelState is PMOD, null otherwise.

**3.0.0 (SPEC-0089, breaking):** `OrderDto.tifTimestamp` is removed. It was never set (always
null); oms-ui no longer reads it. `expireTime` is set on every order from its time in force and says
when it may be expired ([Order Expiry and Close](../../capabilities/order-expiry-and-close.md)).

Each `OrderDto` carries `eventVersion`: the order's latest event-log version, the same number its
newest `oms_orders` message carries as `eventId` (absent when the order has no events).
Read-your-writes (query API 2.5.0, SPEC-0050): a client that needs to see its own change waits until
search returns the order with `eventVersion` at least the `eventVersion` of the `CommandResult` its
command got. The same number is what a later command sends as `expectedVersion`
([Command API](command-api.md)). Since
SPEC-0027 it is the order row's own version, read with the order, so it always belongs to the state
on the page; `txNr` reports the same number (it was a separate counter, one lower, before). The
trade blotter uses it to drop live events the snapshot already contains.

## Authentication

Every `/api/query/**` call, the admin views included, needs a valid bearer token on both oms-core
and the read-only query service (SPEC-0097); without one the answer is `401`
(`urn:oms:error:unauthorized`). The rules are those of the
[Command API](command-api.md#authentication). oms-streaming-service reads the snapshot searches with
the subscriber's own token, which it forwards (SPEC-0105); it has no token of its own.

**Roles (SPEC-0098, query API 3.2.0).** Every authenticated caller may read the order, execution,
event and command queries, whatever its roles, limited to its accounts (below). The
**Admin operations** (`/api/query/admin/**`, tag `Admin`) need the role `oms-ops`: any other
authenticated caller gets `403` with an RFC 7807 problem of type `urn:oms:error:forbidden`, and one
WARN line `Request refused for missing role: principal=… method=… path=… roles=…`. The rule is a
path rule in `SecurityConfig.ADMIN_PATHS`; an Admin operation added later (SPEC-0099's redrive)
is added there. In dev, the user `ops-1` and the client `oms-ops-dev` hold `oms-ops`.

## Caller entitlements

`GET /api/query/me` (SPEC-0130, tag `User`, schema `UserEntitlementsDto`) tells the caller what
oms-core lets it do, so a client offers only that. Any authenticated caller may call it, on oms-core
and on the read-only query service; without a token it is `401`.

```json
{ "user": "trader-1", "commandTypes": ["OrderCancelRequestCmd", "OrderCreateCmd", "OrderPlaceCmd", "OrderReplaceRequestCmd"], "admin": false }
```

- `user`: the authenticated name.
- `commandTypes`: the command types the caller may send, sorted. It is derived from the same
  registry the command API enforces (`CommandRegistrations`, through
  `CommandAuthorizer.allowedTypes`), so it cannot drift from what `/api/command/execute` accepts.
- `admin`: whether the caller holds `SecurityConfig.ADMIN_ROLE` (`oms-ops`), the role the Admin
  operations and the operator actuator endpoints require.

A caller without any OMS role gets `commandTypes: []` and `admin: false`, not an error. oms-ui's
tabs follow this answer ([Tabs by role](../../ui/admin-ui.md#1-main-application-shell-apptsx)).

## Account entitlements

Since query API 3.3.0 (SPEC-0105) every order and execution read returns only rows of orders whose
`account` is in the reader's `oms_accounts` token claim; `*` means every account. Rules (how they are
answered: [Query Engine](../../framework/query-engine.md#entitlements)):

- No claim, or an empty one: the reader sees nothing. Orders without an account are visible only to
  all-accounts readers.
- `/search`, `/executions/search` and `/executions`: only entitled rows, and `totalElements` counts
  only those. An `account` filter is intersected with the entitlement (an empty page, not an error).
- `/orders/{orderId}` and `/tree`: another account's order is 404, the same problem
  (`urn:oms:error:not-found`) as an unknown order; a tree omits nodes of other accounts.
- `/orders/{orderId}/events` and `/commands`: a reader not entitled to every account gets that 404
  for an unknown or unentitled order; an all-accounts reader gets `[]` for an unknown order, as
  before.
- In dev, `trader-1` holds every seeded account; `ops-1` and the client-credentials clients hold
  `*` ([Local Docker Stack](../../infrastructure/local-docker-stack.md)).

## One order and its tree

Since query API 2.8.0 (SPEC-0021), tag `Orders`, implemented by `OrderQueryController` →
`OrderQueryService`:
- `GET /api/query/orders/{orderId}` (`getOrder`): one order as `OrderDto`, with `eventVersion` as on
  `/search`.
- `GET /api/query/orders/{orderId}/tree` (`getOrderTree`): the order and every order whose
  `rootOrderId` is it (children, grandchildren and deeper), as a flat `OrderDto` list. The root
  comes first, then the others in creation order. The client rebuilds the hierarchy from
  `parentOrderId`.
  - An order without children gives a list holding only itself.
  - A non-root order also gives only itself, since descendants carry the root's id.
- **Unknown order.** Both answer 404 Problem+JSON (`urn:oms:error:not-found`).

They replace the hidden, uncontracted `/api/orders/**` endpoints (`OrderController`), which no
longer exist.

## Served by oms-core and by the query service

Every operation of this API, except the admin ones below, is also served by the read-only **query
service** on 8093: oms-core in profile `query` against the archive replica (SPEC-0021, see
[State Store](../../architecture/concepts/state-store.md#read-only-query-service)).
- **The same answers.** It gives the same answers on the same data.
- **Replication lag.** It sees the primary's changes after the replication lag, shown at
  `/actuator/health/replica`.
  - Read-your-writes works as above: wait until the order's `eventVersion` reaches the command's.
- **Archived orders.** It also keeps orders archived from oms-core (SPEC-0052), which oms-core
  answers with 404.
- **Admin operations.** `/api/query/admin/**` reads the outbox and Kafka, so it is not served there
  (404 for an `oms-ops` caller, 403 for anyone else).

## Order command log

`GET /api/query/orders/{orderId}/commands` (`getOrderCommands`, generated `OrdersApi`, implemented by
`OrderQueryController`, since query API 2.3.0, SPEC-0046) returns every command received for one
order and what became of it, oldest first (`receivedAt`, then the order they were logged).
- **Shape.** Each `CommandLogEntryDto` carries `commandId`, `type`, `orderId`, `receivedAt`,
  `source` (`REST`, `KAFKA`, `SCHEDULER`, `REDRIVE`), `principal`, `outcome` (`APPLIED`, `REFUSED`,
  `FAILED`, `FORBIDDEN`), `reason`, `eventVersion` and `payload`.
- **Payload (SPEC-0146).** What was sent, as JSON, for a command that was not applied; absent for an
  applied one, whose command is the `transaction` of its event, on older rows, and when it could
  not be stored (over 32,768 characters, or with a NUL character), which `reason` then says. `REDRIVE` rows
  record an operator's redrive of one of the order's outbox messages, and their payload says how it ended.
- **Attempts.** A Kafka command that failed and was retried appears once per attempt.
- **No entries.** An order id with nothing logged gives `200 []`.

See [Command Log](../model/command-log.md).

## Order event log

`GET /api/query/orders/{orderId}/events` (`getOrderEvents`, generated `OrdersApi`, implemented by
`OrderQueryController`, SPEC-0035) returns every entry of one order's event log, oldest first. Each
`OrderEventDto` carries `orderId`, `version`, `event` (`OrderEventType`: `NEW_ORDER`, `ACK`,
`PARTIAL_FILL`, `FILL`, `CXL`, `REJ`, `CXL_REQUEST`, `CXL_REJ`, since query API 2.1.0 `EXP`, `CLOSE`, and since 2.2.0 `EXEC_BUST`, `EXEC_CORRECT`, `EXEC_WHACK`, since 2.9.0 `PLACE`, `CHILD_REJ`, `CHILD_CXL`, `CHILD_EXP`, and since 2.10.0 (SPEC-0023) `REPLACE_REQUEST`, `REPLACE`, `REPLACE_REJ`, `CHILD_CXL_REJ`, `CHILD_REPLACE`, `CHILD_REPLACE_REJ`, and since 2.11.0 (SPEC-0030) `CHILD_EXEC_BUST`, `CHILD_EXEC_CORRECT`), `commandId`, `resultingState`,
`timeStamp`, `transaction` (the causing command as JSON, with its `type`) and `orderSnapshot` (the
order after the change, as an `OrderDto`). Since 2.4.0 (SPEC-0049) each entry also carries
`correlationId`, `causationId`, `principal`, `source` (`REST`, `KAFKA`, `SCHEDULER`) and `changes`
(the fields the event changed, as `{"<field>": {"from": old, "to": new}}`, decimals exact), all null
on events recorded before SPEC-0049; see [Order Event](../model/order-event.md). Since 2.9.0 (SPEC-0022) each entry also carries `rootOrderId` (null before SPEC-0022, meaning the order itself) and, on a client order's event that a market order's event caused (`PLACE`, `CHILD_*`, its `PARTIAL_FILL`/`FILL`, or the resolution of its cancel or replace), and since SPEC-0023 on a market order's request that its client order's request caused, `causedByOrderId` and `causedByVersion`. The database id is not exposed. An order id without
events gives `200 []`; whether the order exists is answered by `/search`. It replaces the former hidden,
uncontracted event-log endpoint outside `/api/query`, which no longer exists. The developer cockpit's
API Explorer follow-up reads it. Since 2.2.0 (SPEC-0044), the optional query parameter `execId`
narrows the result to the entries about one execution: its fill and any bust, correction or whack
of it, matched on `order_events.exec_id`. An execId the order does not have gives `200 []`.

Since SPEC-0111 each `orderSnapshot` is the stored snapshot brought to the current event schema
version before it is mapped. For entries recorded before SPEC-0027, its `txNr` therefore equals the
entry's `version`. If an entry was written by a newer build than the one answering, the response is a
`500` problem with `type` `urn:oms:error:unsupported-event-schema-version`, and its `storedVersion`
and `currentVersion` properties name both versions. No partial snapshot is returned. See
[State Store](../../architecture/concepts/state-store.md), "Event schema versions and upcasting".

## Fills with their order

`GET /api/query/executions` (`getExecutions`, generated `ExecutionsApi`, implemented by
`ExecutionViewController`, SPEC-0020) returns fills from the `order_execution_projection` table
(named `order_execution_view` before SPEC-0045) of the
[order-execution projection](../../architecture/concepts/projections.md). The response contract did not change
with the rename. Each `ExecutionViewDto` has the fill (`execId`,
`lastQty`, `lastPx`, `execType`, `lastCapacity`, `lastMkt`, `transactTime`), the order as of that
fill (identity, account, side, instrument, price, quantities, state), `orderVersion` and
`tradeDate`. Filters `orderId`, `rootOrderId` (an order without a root is its own root), `account`,
`transactTimeFrom` (inclusive) and `transactTimeTo` (exclusive) combine with AND. Results are
oldest first, or newest first with `order=newest` (SPEC-0067; `order=oldest` is the default and an
unknown value gives 400), at most `limit` (default 1000, max 5000), so with `newest` the limit
keeps the most recent fills. No match gives `200 []`. This read model is for booking and
downstream systems. oms-ui's REST execution blotter and the streaming service (since SPEC-0071)
read stored fills through the execution search below.

Used by the trade blotter's initial snapshot ([Real-time Streaming](../../capabilities/real-time-streaming.md)),
the admin UI and AI agents that need live order data (the knowledge server has no order tool since SPEC-0080). Capability: [Order Query](../../capabilities/order-query.md).

## Execution search

`GET /api/query/executions/search` (`searchExecutions`, in `ExecutionsApi`, implemented by
`ExecutionViewController` → `ExecutionQueryService`, since 2.6.0, SPEC-0070) searches stored fills,
the `executions` table, the way `/search` searches orders:
- **Filters:** every parameter except `page`, `size` and `sort`: `field` (equals), `field__like`
  (contains, ignoring case; one `%` at each end is dropped), `field__gt|gte|lt|lte`,
  `field__between=a,b` (either side may be empty). Strings: `execId`, `orderId`, `rootOrderId`,
  `symbol`, `securityId`, `execType`, `lastMkt`, `lastCapacity`; numbers: `id` (since 3.6.0), `lastQty`, `lastPx`,
  `cumQty`, `leavesQty`, `avgPx`, `orderVersion`; time: `transactTime`; enums (equals, `field__in=a,b`):
  `status` (`APPLIED`, `BUSTED`, `CORRECTED`), `securityIdSource`. Unknown fields and malformed
  values are ignored; an enum value that does not exist matches nothing.
- **Paging and sorting:** `page` (default 0), `size` (1–500, default 50), `sort=field[,ASC|DESC];…`
  over the fields above or `id`. Default `id,DESC`: the most recently stored fill first. A size
  outside 1–500 or a sort field an execution does not have gives 400 Problem+JSON.
- **Response:** `PagedExecutionDto` = `content` (`ExecutionDto`: `id`, the fields above,
  `transactTime`, `status`, `orderVersion`, and since 2.11.0 `execRefId`: on a correcting execution,
  the `execId` it replaces (SPEC-0030); no order fields) and `page` (`size`, `totalElements`,
  `totalPages`, `number`).

It replaced the hidden, uncontracted `GET /api/executions`, which no longer exists. oms-ui's REST
execution blotter reads it, so its filters apply (they were ignored before).

## Tradable instruments

Since query API 3.4.0 (SPEC-0123), tag `Instruments`: `GET /api/query/instruments?symbols=AAPL,F,…`
(`getInstruments`, generated `InstrumentsApi`, implemented by `InstrumentQueryController` →
`ReferenceDataService.activeInstruments`). It returns the given symbols that a new order may name.
- **Parameters:** `symbols`, comma-separated, 1–100 symbols of at most 64 characters each. None,
  more than 100 or a longer symbol gives 400 Problem+JSON.
- **Response:** `200` with an array of `InstrumentDto` (`symbol`, `name`), sorted by symbol. It holds
  only the active rows of oms-core's [reference data](../model/reference-data.md). Unknown and inactive
  symbols are left out, not errors. Matching is exact and case-sensitive.
- **Access:** any authenticated caller. There is no entitlement filter, because instruments are not
  account data. The read-only query service serves it too.

oms-ui's order entry uses it to mark the price service's lookup results that oms-core would refuse
([Order Entry](../../ui/order-entry.md)).

## Operations: outbox and dead letters

Since query API 2.7.0 (SPEC-0075), tag `Admin`: generated `AdminApi`, implemented by
`AdminController`. These are read-only operator views, behind oms-ui's Outbox and Dead letters tabs.
Errors are Problem+JSON. Acting on what they show (redriving a stuck outbox message or a command
dead letter, SPEC-0099) is in the command API:
[Command API](command-api.md#redrive-operator-actions).

**The outbox,** read by `OutboxInspector`:
- `GET /api/query/admin/outbox/summary`: the messages waiting, counted by state, and
  `maxAttempts`, plus `oldestWaitingCreatedAt` and `oldestWaitingAgeSeconds`. Those two cover pending
  or held messages, as the `oms.outbox.oldest.age` gauge does.
  - **PENDING:** being sent or retried, including a message waiting out its back-off. Unlike the `oms.outbox.pending` gauge, which counts every row, it
    excludes stuck and held messages.
  - **STUCK:** parked (SPEC-0077): dead-lettered to `<topic>.oms-core.DLT`, or refused by that topic,
    and no longer sent. That happens at once for a failure that cannot succeed, or once a retryable
    one outlasts `kafka.error-policy.retry-for` or `kafka.outbox.max-attempts` (the backstop,
    reported as `maxAttempts`). The count equals `oms.outbox.stuck`.
  - **HELD:** waits behind a stuck message of the same topic and key, so it isn't published out of
    order.
- `GET /api/query/admin/outbox/messages?state&page&size`: the messages oldest first, optionally of
  one state, with `size` from 1 to 200 (default 50). `PagedOutboxMessageDto` carries, per message:
  - id, state, type, topic and key (the Kafka key, the outbox's aggregate id);
  - order, execution and version;
  - payload type, created time, attempts, max attempts and last error.
- `GET /api/query/admin/outbox/messages/{id}`: one message with its payload decoded to JSON (projection
  and legacy messages). A pointer message has no payload; its order, execution and version say what
  the record will be built from. A message published meanwhile gives 404.

**Dead letters,** read by `DeadLetterReader`:
- `GET /api/query/admin/dead-letters`: every topic ending in `.DLT`, with its partitions and record
  count.
- `GET /api/query/admin/dead-letters/{topic}/records?limit`: the latest `limit` records (1 to 500,
  default 50), newest first. Each has:
  - its partition, offset, time and key;
  - the original topic, partition, offset and time, and the exception class, message and cause, all
    from Spring Kafka's `kafka_dlt-*` headers;
  - the value decoded: `AVRO` (through the schema registry) as `payload`, else `TEXT` or `BINARY`
    (hex) as `payloadText`;
  - every header.

  A topic not ending in `.DLT` gives 400; an unknown one, 404.
- **No side effects.** Records are read by a short-lived consumer with no consumer group: nothing is
  consumed away and no offset is committed.
- **Topics.** Each service writes its own `<source topic>.<service>.DLT` (SPEC-0077), e.g.
  `commands.oms-core.DLT`, and adds the headers `dlt-source` (`consumer` or `producer`) and
  `dlt-service`, shown among the record's headers.
- **Bounded.** Every Kafka call is bounded, so an unreachable or disabled Kafka gives 503 within
  10 s.
