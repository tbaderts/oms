---
type: Requirement
title: "Enforce pre-trade limits per account"
description: "A new order is refused when it would breach its account's maximum order quantity, maximum order notional or maximum open exposure, when the account has no limits, or when a MARKET order cannot be priced."
tags: [functional, order-capture, risk]
status: draft
updated: "2026-12-28T11:47:37Z"
id: "FR-057"
priority: "must"
implementation: "implemented"
capability: "/capabilities/order-capture.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-12-05T16:00:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/command/validation/OrderRules.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/limits/PreTradeLimitService.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/limits/PriceServiceReferencePriceSource.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/limits/ReferencePricePrefetch.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/limits/CircuitBreakingReferencePriceSource.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ReferencePriceOutsideTransactionIntegrationTest.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/limits/PreTradeLimitMetrics.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/repository/OrderRepository.java"
  - resource: "repo:oms-core/src/main/resources/db/changelog/028-account-limits.yaml"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/limits/PreTradeLimitRulesTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/PreTradeLimitIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/PreTradeLimitConcurrencyIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/PreTradeLimitKafkaIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/PreTradeLimitPriceServiceIntegrationTest.java"
---
# Enforce pre-trade limits per account

Every account has three pre-trade limits (SPEC-0103), held in the `account_limit` table of the
[reference data](../../domain/model/reference-data.md), in one currency:

- **maximum order quantity**: the largest `orderQty` of one order;
- **maximum order notional**: the largest [order notional](../../domain/model/glossary.md) of one
  order, `orderQty × check price`;
- **maximum open exposure**: the largest [open exposure](../../domain/model/glossary.md) the account
  may have once the new order is added.

A new order (`OrderCreateCmd`, over HTTP or Kafka) that would breach any of them is refused and writes
nothing, as every create refusal does ([FR-002](FR-002-validate-new-orders.md)): HTTP 400 with a
`CommandResult` of status `FAILED`; on Kafka, `REFUSED` in the command log, acknowledged, not
dead-lettered. Equal to a limit is accepted.

## The rules

Six rules at the end of the [FR-002](FR-002-validate-new-orders.md) rule list, after every field and
reference-data rule:

| Rule id | Refuses when | Message |
|---|---|---|
| `account-has-limits` | the account has no `account_limit` row | `Account A has no pre-trade limits` |
| `limit-currency-matches` | `settlCurrency` is set and differs from the limit currency (case-insensitive) | `Account A: settlement currency X differs from its pre-trade limit currency USD` |
| `reference-price-available` | a MARKET (or MARKET_ON_CLOSE) order, and the price service has no quote or does not answer | `No reference price is available for SYM: the price service has no quote` / `… is unavailable` |
| `max-order-qty` | `orderQty` > maximum order quantity | `Account A: order quantity n exceeds the maximum order quantity limit of n` |
| `max-order-notional` | notional > maximum order notional | `Account A: order notional n USD exceeds the maximum order notional limit of n USD` |
| `max-open-exposure` | open exposure + notional > maximum open exposure | `Account A: open exposure n USD plus this order's n USD exceeds the maximum open exposure limit of n USD` |

They apply to creates only, and not to a create whose `(sessionId, clOrdId)` already exists: that is
still reported as a duplicate ([FR-004](FR-004-reject-duplicate-client-order-id.md)).

## Valuing an order

- **Check price:** `price` for LIMIT and STOP_LIMIT, `stopPx` for STOP, and for MARKET orders the
  `last` of the [price service](../../architecture/context/price-service.md) quote, live or an
  end-of-day close, with no buffer. Priced orders never call the price service.
- A MARKET order's quote is stored on the order as `referencePx`, which values it in later exposure
  sums.
- **Fail closed:** no quote (404, or no positive last) or no answer within the timeouts (connect 1 s,
  read 3 s) refuses a MARKET order within 5 s. There is no retry and no cache in oms-core.
- **Fetched before the transaction** (SPEC-0138). The quote is asked for once, before the create's
  database transaction begins, so a slow price service holds no database connection and no lock. The
  rule uses that answer; LIMIT, STOP and STOP_LIMIT creates and other commands ask nothing.
- **Circuit breaker** (SPEC-0138). After `OMS_PRICE_SERVICE_CIRCUIT_FAILURES` (default 5)
  consecutive answers "unavailable", the price service is not asked for
  `OMS_PRICE_SERVICE_CIRCUIT_OPEN_FOR` (default 30 s): MARKET creates are refused at once as
  `… is unavailable`. Then one create makes a trial call; a quote or "no quote" closes the circuit,
  another failure opens it again, and creates during the trial are refused. "No quote" never counts
  as a failure. A threshold of 0 switches the breaker off.
- **Currency:** there is no FX conversion. An order whose `settlCurrency` differs from the limit
  currency is refused, so non-USD instruments are refused for accounts with USD limits. An absent
  `settlCurrency` is taken as the limit currency.

## Open exposure

The gross sum, buys and sells added, of `leavesQty × check price` over the account's orders in NEW,
UNACK and LIVE. Partial fills reduce it; fills, cancels, rejects and expiry release it. A market order
placed from a client order (`OrderPlaceCmd`) is not counted again: its client order's own `leavesQty`
already is.

Creates for one account are serialised: the exposure rule locks the account's `account_limit` row
(`SELECT … FOR UPDATE`) before summing, and holds it to commit, so concurrent creates cannot spend
the same exposure twice.

## Known gaps

- **Replace and placement are not checked.** An `OrderReplaceCmd` that raises quantity or price can
  take an account past its limits. A placement is bounded only by its client order: by its quantity, and
  by its limit price ([FR-059](FR-059-respect-client-limit.md)). A follow-up ticket closes the replace gap.
- **MARKET orders created before SPEC-0103** have no `referencePx` and count zero while they stay
  open. DAY orders expire at end of day, so the gap closes within a day of deployment.
- Limits are maintained by changelog or SQL; there is no API or UI for them. Lowering a limit does
  not re-check open orders.
- A new account needs its own `account_limit` row in its own changeset; without one, its orders are
  refused.

## Observability

Every refusal by these rules increments `oms_pretrade_limit_refusals{limit}` (Micrometer
`oms.pretrade.limit.refusals`), with `limit` one of `no_limits`, `currency`, `no_reference_price`,
`order_qty`, `order_notional`, `open_exposure`. The command's one WARN line names the clOrdId and the
reason (SPEC-0141); the account, rule id, limit and attempted value are logged at DEBUG. A price-service failure logs a WARN with the symbol and elapsed time.
The circuit logs a WARN when it opens and an INFO when it closes, and the gauge
`oms_pretrade_price_service_circuit_open` is 1 while it refuses.

**Implemented**: `PreTradeLimitRulesTest` and `OrderRulesTest` (each rule passes and refuses),
`PreTradeLimitIntegrationTest` (HTTP refusals, exposure after cancel, fills and placement, MARKET
valuation, metric), `PreTradeLimitConcurrencyIntegrationTest` (10 concurrent creates, one accepted),
`PreTradeLimitKafkaIntegrationTest` (Kafka refusal, not dead-lettered) and
`PreTradeLimitPriceServiceIntegrationTest` (silent or quote-less price service),
`ReferencePriceOutsideTransactionIntegrationTest` (a slow price service holds no connection over REST
or Kafka; the circuit opens, refuses without a call and closes after a trial) and
`CircuitBreakingReferencePriceSourceTest`.

Capability: [order-capture](../order-capture.md).
