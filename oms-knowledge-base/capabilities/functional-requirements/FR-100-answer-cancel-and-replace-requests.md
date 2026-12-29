---
type: Requirement
title: "Answer cancel and replace requests"
description: "The simulated venue confirms a cancel or replace of what is still open and refuses one that comes too late."
tags: [functional, simulator, cancel, replace, too-late]
status: stable
updated: "2026-12-28T23:11:09Z"
id: "FR-100"
priority: "must"
implementation: "implemented"
capability: "/capabilities/exchange-simulation.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:oms-exchange-simulator/src/main/java/org/omslab/simulator/engine/ExchangeEngine.java"
  - resource: "repo:oms-exchange-simulator/src/test/java/org/omslab/simulator/engine/ExchangeEngineTest.java"
  - resource: "repo:oms-exchange-simulator/src/test/java/org/omslab/simulator/engine/ExchangeEngineReplaceTest.java"
---
# Answer cancel and replace requests

The simulated venue confirms a cancel or replace of what is still open and refuses one that comes too late.

- **Given** a pending cancel or replace on a market order,
- **when** the simulator reads it,
- **then** it cancels the open rest or confirms the change, and refuses when the order is already filled or the new quantity is below what has traded.

The simulator keeps its orders in memory. After a restart it refuses a request for an earlier order as unknown.

Capability: [exchange-simulation](../exchange-simulation.md).
