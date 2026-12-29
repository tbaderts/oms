---
type: Requirement
title: "Refuse prices an exchange would refuse"
description: "The simulated venue rejects a limit order whose price is off the tick size or too far through the reference price."
tags: [functional, tick-size, price-collar, simulator, reject]
status: stable
updated: "2026-12-28T23:20:29Z"
id: "FR-098"
priority: "should"
implementation: "implemented"
capability: "/capabilities/exchange-simulation.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:oms-exchange-simulator/src/main/java/org/omslab/simulator/engine/LimitPriceRules.java"
  - resource: "repo:oms-exchange-simulator/src/main/java/org/omslab/simulator/engine/OrderEvaluator.java"
  - resource: "repo:oms-exchange-simulator/src/test/java/org/omslab/simulator/engine/LimitPriceRulesTest.java"
  - resource: "repo:oms-exchange-simulator/src/test/java/org/omslab/simulator/engine/OrderEvaluatorTest.java"
---
# Refuse prices an exchange would refuse

The simulated venue rejects a limit order whose price is off the tick size or too far through the reference price.

- **Given** a limit order with a price off the tick size or outside the price collar,
- **when** the simulator evaluates it,
- **then** it is rejected with the reason.

The tick is 0.01, or 0.0001 below 1.00. Only a buy above or a sell below the reference price is held to the collar. It is 10 % up to a reference of 25, 5 % up to 50 and 3 % above.

Capability: [exchange-simulation](../exchange-simulation.md).
