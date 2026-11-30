---
aliases: [functional-requirements/FR-015-bust-executions]
type: Requirement
title: "Bust executions"
description: "An ExecutionBustCmd reverses a previously applied execution and restores the order quantities and state."
tags: [functional, execution-processing]
status: draft
updated: "2026-11-30T12:00:00Z"
id: "FR-015"
priority: "should"
implementation: "implemented"
capability: "/capabilities/execution-processing.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-contracts/src/main/avro/ExecutionBustCmd.avsc"
  - resource: "/domain/concepts/execution-reporting.md"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/execution/ExecutionLifecycleCommandProcessor.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/execution/tasks/ApplyExecutionLifecycleTask.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/ExecutionBustIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/ExecutionTreeRippleIntegrationTest.java"
---
# Bust executions

Specified in [Execution Reporting](../../domain/concepts/execution-reporting.md) (bust workflows), built in SPEC-0030 ([Execution Processing](../execution-processing.md)): the execution becomes BUSTED, the order is recomputed from the executions still applied (FILLED reopens to LIVE), and a record with ExecType H and `execRefId` is published. On a market order the client order follows.

Capability: [execution-processing](../execution-processing.md).

Recording side built in SPEC-0044: the `EXEC_BUST` event with `exec_id`, the execution status (`BUSTED`), and the `OrderExecution` record with ExecType `H` on `oms_order_executions`, through `OrderEventAppender.appendExecutionLifecycleEvent`. Since SPEC-0030 the `OrderExecution` record is staged by the projection, and `oms_executions` receives the ExecType H record too.
