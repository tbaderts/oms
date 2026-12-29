---
type: Requirement
title: "Enforce pre-trade limits per account"
description: "Refuses a new order that breaks its account's pre-trade risk limits (order size, notional, open exposure): the fat-finger and credit check."
tags: [functional, order-capture, pre-trade-risk, fat-finger, credit-limit, exposure]
status: stable
updated: "2026-12-28T23:02:11Z"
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
  - resource: "repo:oms-core/src/main/java/org/omslab/core/repository/OrderRepository.java"
  - resource: "repo:oms-core/src/main/resources/db/changelog/028-account-limits.yaml"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/limits/PreTradeLimitRulesTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/PreTradeLimitIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/PreTradeLimitConcurrencyIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/PreTradeLimitKafkaIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/PreTradeLimitPriceServiceIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/limits/CircuitBreakingReferencePriceSourceTest.java"
---
# Enforce pre-trade limits per account

Every account has three pre-trade limits in one currency, held in its `account_limit` row
([Reference Data](../../domain/model/reference-data.md)):

- **maximum order quantity:** the largest `orderQty` of one order;
- **maximum order notional:** the largest `orderQty` × check price of one order;
- **maximum open exposure:** the most the account may have open once the new order is added.

A new order that would break one is refused and writes nothing. REST answers `400` with the reason. On
Kafka the refusal is in the command log and is not dead-lettered. An order equal to a limit is accepted.

## Pre-trade limit rules

These six rules come last in the list of [FR-002](FR-002-validate-new-orders.md):

| Rule id | Refuses when | Message |
|---|---|---|
| `account-has-limits` | the account has no `account_limit` row | `Account A has no pre-trade limits` |
| `limit-currency-matches` | `settlCurrency` is set and differs from the limit currency | `Account A: settlement currency X differs from its pre-trade limit currency USD` |
| `reference-price-available` | the price service has no quote for a MARKET or MARKET_ON_CLOSE order, or does not answer | `No reference price is available for SYM: the price service has no quote` / `… is unavailable` |
| `max-order-qty` | `orderQty` is above the maximum | `Account A: order quantity n exceeds the maximum order quantity limit of n` |
| `max-order-notional` | the notional is above the maximum | `Account A: order notional n USD exceeds the maximum order notional limit of n USD` |
| `max-open-exposure` | open exposure plus the notional is above the maximum | `Account A: open exposure n USD plus this order's n USD exceeds the maximum open exposure limit of n USD` |

They do not apply to a create whose `(sessionId, clOrdId)` exists: that is reported as a duplicate.

## Valuing an order

- **Check price:** `price` for LIMIT and STOP_LIMIT, `stopPx` for STOP, and the `last` of the
  [price service](../../architecture/context/price-service.md) quote for MARKET and MARKET_ON_CLOSE. That quote is
  stored as `referencePx` and values the order in later exposure sums.
- **No price, no order:** a MARKET order that cannot be priced is refused
  ([NFR-016](../non-functional-requirements/NFR-016-a-price-outage-cannot-stall-commands.md)).
- **One currency:** there is no conversion. A missing `settlCurrency` counts as the limit currency.

## Open exposure of an account

Open exposure is the sum of `leavesQty` × check price over the account's orders in NEW, UNACK and LIVE,
buys and sells added. Fills, cancels, rejects and expiry release it. A market order placed from a client
order is not counted again.

Creates for one account wait for each other: the exposure rule locks the account's `account_limit` row to
commit, so two orders cannot use the same exposure.

## Known gaps of the pre-trade limits

- **A replace is not checked** (TD-25). Raising quantity or price can take an account past its limits. A
  placement is bounded only by its client order.
- Limits change only by changelog or SQL ([FR-090](FR-090-maintain-accounts-and-limits-without-a-release.md)).
  Lowering one does not check open orders again.

Each refusal counts in `oms.pretrade.limit.refusals{limit}`.

Capability: [order-capture](../order-capture.md).
