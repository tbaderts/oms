---
aliases: [functional-requirements/FR-016-whack-executions]
type: Requirement
title: "Manually cancel (whack) executions"
description: "An ExecutionWhackCmd lets an operator cancel an execution manually."
tags: [functional, execution-processing, whack, manual-cancel, undo-a-trade]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-016"
priority: "could"
implementation: "implemented"
capability: "/capabilities/execution-processing.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-contracts/src/main/avro/ExecutionWhackCmd.avsc"
  - resource: "/domain/concepts/execution-reporting.md"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/execution/ExecutionLifecycleCommandProcessor.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/execution/tasks/ApplyExecutionLifecycleTask.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ExecutionBustIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ExecutionTreeRippleIntegrationTest.java"
---
# Manually cancel (whack) executions

`ExecutionWhackCmd` has the effect of a bust, sent by an operator: the execution becomes BUSTED and the
event is `EXEC_WHACK`. Then the order's quantities, average price and state are recomputed from what still counts, so a
FILLED order can go back to LIVE. A record with ExecType H and `execRefId` is published. On a market
order the client order follows.

A second whack of the same execution is refused and changes nothing. The behaviour is in
[Execution Processing](../execution-processing.md). Desk approval is not built.

Capability: [execution-processing](../execution-processing.md).
