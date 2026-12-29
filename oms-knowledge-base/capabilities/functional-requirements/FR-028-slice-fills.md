---
aliases: [functional-requirements/FR-028-slice-fills]
type: Requirement
title: "Split executions into several fills"
description: "A marketable quantity is split into positive slices that sum to the quantity."
tags: [functional, exchange-simulation, fills, partial-fill]
status: stable
updated: "2026-12-28T23:10:26Z"
id: "FR-028"
priority: "should"
implementation: "implemented"
capability: "/capabilities/exchange-simulation.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-exchange-simulator/src/main/java/org/omslab/simulator/engine/FillSlicer.java"
  - resource: "repo:oms-exchange-simulator/src/test/java/org/omslab/simulator/engine/FillSlicerTest.java"
---
# Split executions into several fills

This is the `fixed` fill model, the application default. `simulator.fill-slices`
slices are traded at the reference price, `simulator.fill-delay` apart.

The slices are equal whole units and the last one takes the remainder: 100 in three slices is 33, 33 and 34.
Fewer units than slices reduces the slice count.

The `random` model, which mimics an exchange, is
[FR-058](FR-058-simulate-exchange-like-fills.md).

Capability: [exchange-simulation](../exchange-simulation.md).
