---
aliases: [functional-requirements/FR-016-whack-executions]
type: Requirement
title: "Manually cancel (whack) executions"
description: "An ExecutionWhackCmd lets an operator cancel an execution manually."
tags: [functional, execution-processing]
status: draft
updated: "2026-12-11T12:00:00Z"
id: "FR-016"
priority: "could"
implementation: "implemented"
capability: "/capabilities/execution-processing.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-contracts/src/main/avro/ExecutionWhackCmd.avsc"
  - resource: "/domain/concepts/execution-reporting.md"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/execution/ExecutionLifecycleCommandProcessor.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/execution/tasks/ApplyExecutionLifecycleTask.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/ExecutionBustIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/ExecutionTreeRippleIntegrationTest.java"
---
# Manually cancel (whack) executions

Specified in [Execution Reporting](../../domain/concepts/execution-reporting.md) (whack), built in SPEC-0030 ([Execution Processing](../execution-processing.md)): same effect as a bust, recorded as `EXEC_WHACK`. Desk approval is not built.

Capability: [execution-processing](../execution-processing.md).

Recording side built in SPEC-0044: the `EXEC_WHACK` event with `exec_id`, the execution status (`BUSTED`), and the `OrderExecution` record with ExecType `H` on `oms_order_executions`, through `OrderEventAppender.appendExecutionLifecycleEvent`. Since SPEC-0030 the `OrderExecution` record is staged by the projection, and `oms_executions` receives the ExecType H record too.
