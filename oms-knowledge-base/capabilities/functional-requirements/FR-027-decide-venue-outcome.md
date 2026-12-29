---
aliases: [functional-requirements/FR-027-decide-venue-outcome]
type: Requirement
title: "Decide the venue outcome of an order"
description: "The simulator prices each symbol from the price service or its static prices, rejects unknown symbols, sub-penny limits and limits through the price collar, fills marketable quantity at the reference price and rests the rest."
tags: [functional, exchange-simulation, venue, fill-or-reject]
status: stable
updated: "2026-12-28T23:17:51Z"
id: "FR-027"
priority: "must"
implementation: "implemented"
capability: "/capabilities/exchange-simulation.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-exchange-simulator/src/main/java/org/omslab/simulator/engine/OrderEvaluator.java"
  - resource: "repo:oms-exchange-simulator/src/test/java/org/omslab/simulator/engine/OrderEvaluatorTest.java"
  - resource: "repo:oms-exchange-simulator/src/test/java/org/omslab/simulator/engine/ExchangeEngineTest.java"
---
# Decide the venue outcome of an order

- **A MARKET order** always trades.
- **A LIMIT order** trades when a buy limit is at or above the reference price, or a sell limit at or below
  it. Otherwise it rests, or is cancelled when its time in force is IMMEDIATE_OR_CANCEL.
- **The fill price** is the reference price. The `random` fill model prints a few ticks around it
  ([FR-058](FR-058-simulate-exchange-like-fills.md)).
- **Rejected:** an unknown symbol, a quantity or limit price that is not positive, an unsupported side, and every other order type, stop orders included.

The price rules are [FR-098](FR-098-refuse-prices-an-exchange-would-refuse.md), the reference price is
[FR-099](FR-099-fill-at-the-price-services-price.md).

Capability: [exchange-simulation](../exchange-simulation.md).
