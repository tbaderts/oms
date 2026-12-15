---
aliases: [functional-requirements/FR-028-slice-fills]
type: Requirement
title: "Split executions into several fills"
description: "A marketable quantity is split into positive slices that sum to the quantity."
tags: [functional, exchange-simulation]
status: draft
updated: "2026-12-14T12:00:00Z"
id: "FR-028"
priority: "should"
implementation: "implemented"
capability: "/capabilities/exchange-simulation.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-exchange-simulator/src/main/java/org/example/simulator/engine/FillSlicer.java"
  - resource: "repo:oms-exchange-simulator/src/test/java/org/example/simulator/engine/FillSlicerTest.java"
---
# Split executions into several fills

This is the `fixed` fill model, the application default (SPEC-0124). `simulator.fill-slices` equal
slices are traded at the reference price, `simulator.fill-delay` apart.

Fewer units than slices reduces the slice count; fractions go into the last slice.

The `random` model, which mimics an exchange, is
[FR-058](FR-058-simulate-exchange-like-fills.md).

Capability: [exchange-simulation](../exchange-simulation.md).
