---
type: Requirement
title: "Fill orders the way an exchange does"
description: "In the random fill model a marketable order trades in a random number of round-lot executions at prices a few ticks around the reference, never through its limit, at random intervals."
tags: [functional, exchange-simulation, fills, random]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-058"
priority: "should"
implementation: "implemented"
capability: "/capabilities/exchange-simulation.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-12-14T12:00:00Z" }
sources:
  - resource: "repo:oms-exchange-simulator/src/main/java/org/omslab/simulator/engine/RandomFillPlanner.java"
  - resource: "repo:oms-exchange-simulator/src/main/java/org/omslab/simulator/engine/ExchangeEngine.java"
  - resource: "repo:oms-exchange-simulator/src/main/java/org/omslab/simulator/config/SimulatorProperties.java"
  - resource: "repo:oms-exchange-simulator/src/test/java/org/omslab/simulator/engine/RandomFillPlannerTest.java"
  - resource: "repo:oms-exchange-simulator/src/test/java/org/omslab/simulator/engine/ExchangeEngineRandomFillTest.java"
---
# Fill orders the way an exchange does

With `simulator.fill-model: random` (the default of the compose stack), a marketable order is
traded as it would be against a real book.

## Count and sizes of random fills

- **Count.** An order of *n* round lots fills in a uniformly random number of executions, from 1 to
  `min(max-fills, n)`.
- **Small orders.** An order of less than two round lots fills in a single execution.
- **Sizes.** Every execution but the last is a whole number of round lots. The last takes the
  remainder, odd lot and fraction included. The executions sum to the order quantity.

## Prices and timing of random fills

- **Prices.** Each execution prints at the reference rounded to its tick, moved by up to
  `price-ticks` ticks either way. A buy limit caps the price and a sell limit floors it, and no
  price is below one tick.
- **Timing.** The first execution trades at once. Each later one trades a random
  `min-delay`–`max-delay` after the previous one.

## Cancels, replaces and repeatable random fills

- **Cancels and replaces.** A cancel request stops the remaining executions. A replace that lowers
  the quantity caps them.
- **Repeatability.** With `seed` set, the same sequence of orders gives the same executions.

The fixed alternative is [FR-028](FR-028-slice-fills.md).

Capability: [exchange-simulation](../exchange-simulation.md).
