---
type: Requirement
title: "Instruct the venue for one order"
description: "A test can tell the simulated venue beforehand to reject, delay, partly fill or cancel one given order, or to answer it wrongly."
tags: [functional, simulator, control-api, testing, partial-fill]
status: stable
updated: "2027-01-02T08:11:41Z"
id: "FR-103"
priority: "should"
implementation: "implemented"
capability: "/capabilities/exchange-simulation.md"
generated: { by: claude-code/claude-opus-5-6, at: "2027-01-01T11:32:01Z" }
sources:
  - resource: "repo:oms-contracts/src/main/openapi/oms-simulator-api.yml"
  - resource: "repo:oms-exchange-simulator/src/main/java/org/omslab/simulator/engine/ExchangeEngine.java"
  - resource: "repo:oms-exchange-simulator/src/test/java/org/omslab/simulator/engine/ExchangeEngineInstructionTest.java"
  - resource: "repo:oms-exchange-simulator/src/test/java/org/omslab/simulator/engine/ExchangeEngineFaultTest.java"
  - resource: "repo:mission-control/test/stack/venue.scenario.ts"
  - resource: "repo:mission-control/test/stack/venueFaults.scenario.ts"
---
# Instruct the venue for one order

A test can tell the simulated venue beforehand to reject, delay, partly fill or cancel one given order, or to answer it wrongly:
repeat or lose an answer, send the fill first, report too much, bust or correct the fill.

- **Given** an instruction for the `sessionId` and `clOrdId` of an order that does not exist yet,
- **when** that order reaches the venue,
- **then** the venue answers it as the instruction says, once, and every other order as usual.

An instruction for an order that the venue has already received is refused. The API is off by default.

The fields, the answers and the limits are on
[Exchange Simulator](../../architecture/context/exchange-simulator.md#45-instructions-for-one-order).

Capability: [exchange-simulation](../exchange-simulation.md).
