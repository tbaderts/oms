---
type: Requirement
title: "Correct executions"
description: "A wrong fill can be replaced by one with the right quantity or price, and the order is recomputed."
tags: [functional, executions, trade-correction, wrong-price]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-074"
priority: "must"
implementation: "implemented"
capability: "/capabilities/execution-processing.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/execution/ExecutionCorrection.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/execution/ExecutionLifecycleCommandProcessor.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ExecutionCorrectionIntegrationTest.java"
---
# Correct executions

A wrong fill can be replaced by one with the right quantity or price, and the order is recomputed.

- **Given** an applied execution,
- **when** `ExecutionCorrectCmd` gives its corrected quantity and price,
- **then** the original is marked CORRECTED, a correcting execution takes its place, and the recomputed order and both executions are published.

A correction is refused, and nothing is written, when its quantity or price is not positive, when it would overfill the order, or when the original no longer counts.

Capability: [execution-processing](../execution-processing.md).
