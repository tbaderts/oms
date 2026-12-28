---
type: concept
title: Order Validation, Pre-Trade Limits and the Trading Calendar
description: What oms-core checks before it accepts a new order. Covers the ordered list of order rules, the per-account pre-trade limits with their reference price, circuit breaker and exposure lock, and the venue trading calendars that set an order's expire time and end of day (SPEC-0102, SPEC-0103, SPEC-0104, SPEC-0138).
tags: [oms-core, validation, pre-trade-limits, trading-calendar, expiry, spec-0102, spec-0103, spec-0104, spec-0138]
verified:
  - by: openwiki/0.11.0
    at: 2026-12-28T19:07:54.453Z
sources:
  - id: openwiki-source-b79fbbd921df689b4bbdc82f
    resource: repo://docker-compose.yml
  - id: openwiki-source-b348d91d4f816ec0fea870d3
    resource: repo://oms-core/src/main/java/org/omslab/core/repository/OrderRepository.java
  - id: openwiki-source-3840f86331809ef63801efb6
    resource: repo://oms-core/src/main/java/org/omslab/core/service/calendar/TradingCalendar.java
  - id: openwiki-source-f0a47f41a3ac7b03c7a6653e
    resource: repo://oms-core/src/main/java/org/omslab/core/service/calendar/VenueResolver.java
  - id: openwiki-source-b9758d3a9a66d443e9785f6f
    resource: repo://oms-core/src/main/java/org/omslab/core/service/command/tasks/ValidateOrderTask.java
  - id: openwiki-source-4ce635fd77b552e7423a7323
    resource: repo://oms-core/src/main/java/org/omslab/core/service/command/validation/OrderRules.java
  - id: openwiki-source-75046ad2a23343ad4a861ca7
    resource: repo://oms-core/src/main/java/org/omslab/core/service/endofday/ExpireTimePolicy.java
  - id: openwiki-source-c18e1fcb9245a27c2e3cae56
    resource: repo://oms-core/src/main/java/org/omslab/core/service/limits/CircuitBreakingReferencePriceSource.java
  - id: openwiki-source-12ef7094cb89835098e4a02b
    resource: repo://oms-core/src/main/java/org/omslab/core/service/limits/PreTradeLimitService.java
  - id: openwiki-source-7c7468aea8bbe211f216e9d6
    resource: repo://oms-core/src/main/java/org/omslab/core/service/limits/ReferencePricePrefetch.java
  - id: openwiki-source-d39741f92723b09cca47f09a
    resource: repo://oms-core/src/main/resources/application.yml
  - id: openwiki-source-b680f473fe1a6d467d39e8fa
    resource: repo://oms-core/src/main/resources/trading-calendar.yml
generated: { by: "claude-code", at: "2026-12-28T19:07:54.453Z" }
---

# Order Validation, Pre-Trade Limits and the Trading Calendar

A new order passes `ValidateOrderTask` before it gets an id. The task runs the rules in `OrderRules` in
order and refuses the order at the first one that fails, with that rule's message. After that,
`AssignExpireTimeTask` sets when the order expires, from its venue's calendar.

```mermaid
flowchart LR
  cmd["OrderCreateCmd"] --"before the transaction" --> pre["ReferencePricePrefetch"]
  pre --"REST, MARKET orders only" --> ps["oms-price-service"]:::container
  pre --"starts the transaction" --> rules["ValidateOrderTask and OrderRules"]
  rules --"JDBC" --> ref[("instrument, account, account_limit, orders")]:::ext
  rules --"first rule that fails" --> no["refused, nothing stored"]
  rules --"all rules pass" --> exp["AssignExpireTimeTask"]
  exp --"venue and session end" --> cal["VenueResolver, TradingCalendars"]
  exp --"expire time set" --> ok["order accepted"]

  classDef container fill:#438dd5,stroke:#2e6295,color:#fff
  classDef ext fill:#8a8a8a,stroke:#6b6b6b,color:#fff
```

The call to the price service happens before the database transaction starts, so a slow price service
never holds a database connection or a lock.

## The order rules

`OrderRules` is the one place that lists the rules (SPEC-0102). Cheap checks on fields come first, then
the lookups, then the limits:

| Group | Checks |
|---|---|
| Required fields | Symbol, side, account, session id, `clOrdId`, order type; a positive quantity |
| Prices | LIMIT and STOP_LIMIT need a price, STOP and STOP_LIMIT a stop price; prices are positive |
| Time in force | GOOD_TILL_CANCEL is not supported (SPEC-0093). GOOD_TILL_DATE needs an `expireTime` after the time the order was received |
| Reference data | The instrument and the account exist and are active |
| Order tree | A client order is not the parent: its market orders are placed with `OrderPlaceCmd`. See [Order Trees](order-trees.md) |
| Pre-trade limits | The six rules below |

Every rule has an id. `OrderRulesTest` needs a passing and a refused case for each and fails when a rule
is added without them.

`GET /api/query/instruments` answers which symbols are active, so a client can check before it sends.

## Pre-trade limits

The table `account_limit` holds one row per account: a maximum order quantity, a maximum order notional, a
maximum open exposure and their currency (changelog 028, SPEC-0103). An account without a row cannot
create orders.

| Rule | Refuses when |
|---|---|
| `account-has-limits` | The account has no limits |
| `limit-currency-matches` | The order names a settlement currency other than the limits' currency |
| `reference-price-available` | The order has no price of its own and the price service has none |
| `max-order-qty` | The quantity is above the limit |
| `max-order-notional` | Quantity × check price is above the limit |
| `max-open-exposure` | The account's open exposure plus this order's notional is above the limit |

- **Check price:** the price for LIMIT and STOP_LIMIT, the stop price for STOP, and the price service's
  last price for MARKET and MARKET_ON_CLOSE. That last price is stored on the order as `referencePx`.
- **Open exposure:** open quantity × check price, added over the account's open orders, buys and sells
  alike. A market order placed from a client order is left out, because the client order already counts
  it.
- **Concurrent orders:** `max-open-exposure` runs last. It locks the account's limit row until the
  transaction ends and reads the limit again, so two orders cannot use the same exposure.
- **A resent order** skips the limit rules. Storing it then fails as a duplicate, which is the answer the
  client needs.

The limits apply when an order is created. A placement is bounded by its client order's quantity and
limit price instead.

### When the price service does not answer

The check **fails closed**: without a reference price, a MARKET order is refused. LIMIT, STOP and
STOP_LIMIT orders do not need the service.

`CircuitBreakingReferencePriceSource` keeps an outage from slowing every order down (SPEC-0138). One call
may take 1 s to connect and 3 s to read. After 5 failures in a row the circuit opens, and MARKET orders
are refused at once for 30 s. Then one trial call decides whether it closes. "No quote" is an answer, not
a failure. Each instance has its own circuit.

## Trading calendar

`trading-calendar.yml` holds a calendar for each venue: its time zone, its end-of-day time, the weekdays
without trading, the holidays and the early closes (SPEC-0104).

**The venue of an order** is its `exDestination`, else its `securityExchange`, else the default venue,
`XNAS`. A venue without a calendar uses the default one; that is logged and counted.

**The expire time** is set once, on creation, by `ExpireTimePolicy`:

| Time in force | Expires |
|---|---|
| DAY, none, and those bound to the session (IOC, FOK, at the opening, at the close, good till crossing) | At the end of the venue's first session at or after the order was received |
| GOOD_TILL_DATE | At the client's `expireTime` |

A DAY order received on a Saturday therefore expires on the next trading day. The jobs that expire orders
and close the day use the same calendars; see
[Order Lifecycle and Execution Processing](order-and-execution-flows.md).

The holidays of `XNAS` are maintained by hand and cover the time until 2027-12-31. The gauge
`oms.trading-calendar.coverage.days` counts down to that date. The local stack adds `XSIM`, the simulated
venue, with trading on every day of the week.

## Metrics

| Metric | Meaning |
|---|---|
| `oms.pretrade.limit.refusals` | Orders refused by a limit rule, by type of limit |
| `oms.pretrade.price_service.circuit_open` | 1 while the circuit is open |
| `oms.limits.account-lock`, `oms.limits.open-exposure` | Time to lock the account's limit row and to add up its exposure (SPEC-0116) |
| `oms.trading-calendar.unknown-venue` | Orders that named a venue without a calendar |
| `oms.trading-calendar.coverage.days` | Days until a venue's holiday data ends |

## Configuration

| Variable | Default | Effect |
|---|---|---|
| `OMS_PRICE_SERVICE_URL` | `http://localhost:8098` | The [price service](../services/price-service.md) |
| `OMS_PRICE_SERVICE_CONNECT_TIMEOUT`, `OMS_PRICE_SERVICE_READ_TIMEOUT` | 1 s, 3 s | Limits of one call |
| `OMS_PRICE_SERVICE_CIRCUIT_FAILURES`, `OMS_PRICE_SERVICE_CIRCUIT_OPEN_FOR` | 5, 30 s | The circuit; 0 failures switches it off |
| `OMS_END_OF_DAY_TIME`, `OMS_END_OF_DAY_ZONE` | 17:00, `America/New_York` | Used by the default venue when its calendar sets none |

## Tests

- Rules: `OrderRulesTest`, `PreTradeLimitRulesTest`.
- Limits: `PreTradeLimitServiceTest`, `PreTradeLimitIntegrationTest`,
  `PreTradeLimitConcurrencyIntegrationTest`, `PreTradeLimitPriceServiceIntegrationTest`.
- Reference price: `CircuitBreakingReferencePriceSourceTest`,
  `ReferencePriceOutsideTransactionIntegrationTest`.
- Calendar: `TradingCalendarTest`, `ShippedTradingCalendarTest`, `ExpireTimePolicyVenueTest`,
  `TradingCalendarIntegrationTest`.

Related: [Command Intake and Dispatch](command-processing.md),
[Task Pipelines and State Machines](task-pipelines-and-state-machines.md).
