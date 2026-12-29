---
aliases: [functional-requirements/FR-015-bust-executions]
type: Requirement
title: "Bust executions"
description: "An ExecutionBustCmd reverses a previously applied execution and restores the order quantities and state."
tags: [functional, execution-processing, bust, trade-break, undo-a-trade]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-015"
priority: "should"
implementation: "implemented"
capability: "/capabilities/execution-processing.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-contracts/src/main/avro/ExecutionBustCmd.avsc"
  - resource: "/domain/concepts/execution-reporting.md"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/execution/ExecutionLifecycleCommandProcessor.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/execution/tasks/ApplyExecutionLifecycleTask.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ExecutionBustIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ExecutionTreeRippleIntegrationTest.java"
---
# Bust executions

`ExecutionBustCmd` marks the execution as BUSTED and records `EXEC_BUST`. Then
the order's quantities, average price and state are recomputed from what still counts, so a
FILLED order can go back to LIVE. A record with ExecType H and `execRefId` is published. On a market
order the client order follows.

A second bust of the same execution is refused and changes nothing. The behaviour is in
[Execution Processing](../execution-processing.md).

Capability: [execution-processing](../execution-processing.md).
