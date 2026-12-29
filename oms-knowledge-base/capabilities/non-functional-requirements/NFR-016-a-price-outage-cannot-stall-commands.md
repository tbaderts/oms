---
type: Requirement
title: "A price outage cannot stall commands"
description: "When the price service is slow or down, orders that need a price are refused quickly and all other commands go on."
tags: [non-functional, reliability, circuit-breaker, price-service]
status: stable
updated: "2026-12-28T22:47:40Z"
id: "NFR-016"
priority: "must"
implementation: "implemented"
capability: "/capabilities/order-capture.md"
category: "reliability"
metric: "Wait for the price service, and failures until the circuit opens"
target: "Connect 1 s, read 3 s; opens after 5 failures in a row, for 30 s (configured defaults)"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T22:47:40Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/limits/CircuitBreakingReferencePriceSource.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/limits/ReferencePricePrefetch.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/config/PriceServiceConfig.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/limits/CircuitBreakingReferencePriceSourceTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/limits/PriceServiceReferencePriceSourceTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ReferencePriceOutsideTransactionIntegrationTest.java"
---
# NFR-016 A price outage cannot stall commands

When the price service is slow or down, orders that need a price are refused quickly and all other commands go on.

| Category | Metric | Target |
|---|---|---|
| reliability | Wait for the price service, and failures until the circuit opens | Connect 1 s, read 3 s; opens after 5 failures in a row, for 30 s (configured defaults) |

## How it is met

- Only a create of type `MARKET` or `MARKET_ON_CLOSE` needs a price, for the pre-trade limits
  ([FR-057](../functional-requirements/FR-057-enforce-pre-trade-limits.md)).
- `ReferencePricePrefetch` asks for it before the transaction begins, so no database connection is held meanwhile.
- After 5 failures in a row `CircuitBreakingReferencePriceSource` refuses without a call. After 30 s one trial call
  decides whether the circuit closes.
- Without a price the order is refused with the reason. The gauge `oms.pretrade.price_service.circuit_open` shows the state.

The settings are under `oms.pre-trade.price-service`.

## How it is verified

- `ReferencePriceOutsideTransactionIntegrationTest`: with a pool of one connection, a fill goes through while a create
  waits for its price; an open circuit refuses at once.
- `CircuitBreakingReferencePriceSourceTest`: opening, trial call and closing.
- `PriceServiceReferencePriceSourceTest`: a slow or unreachable service counts as unavailable within 5 s.

## Known gaps

- Orders of these two types cannot be entered during an outage. There is no fallback price in oms-core.

Capability: [Order Capture](../order-capture.md).
