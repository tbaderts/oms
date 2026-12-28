---
aliases: [functional-requirements/FR-013-apply-fills]
type: Requirement
title: "Apply fills to LIVE orders"
description: "An ExecutionCreateCmd for a LIVE order adds lastQty to cumQty, recomputes leavesQty, keeps the order LIVE or moves it to FILLED, and records PARTIAL_FILL or FILL."
tags: [functional, execution-processing]
status: draft
updated: "2026-12-28T11:47:37Z"
id: "FR-013"
priority: "must"
implementation: "implemented"
capability: "/capabilities/execution-processing.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/execution/ExecutionCommandProcessor.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/execution/tasks/ValidateExecutionTask.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/execution/tasks/CalculateOrderQuantitiesTask.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/execution/tasks/DetermineOrderStateTask.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/execution/tasks/UpdateOrderTask.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ExchangeWorkflowIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/EventSourcingIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderLifecycleIntegrationTest.java"
---
# Apply fills to LIVE orders

Required: orderId, execId, positive lastQty and lastPx, and the order in LIVE (an execution before
the acknowledgement is refused). `cumQty` += `lastQty`; `leavesQty` = `orderQty` − `cumQty`;
FILLED when `leavesQty` = 0. The fill records the order's average price `avgPx` = Σ(lastQty × lastPx) ÷
`cumQty` over the applied fills, scale 8, HALF_EVEN (SPEC-0041). The execution and the updated order
are persisted in one transaction.

Capability: [execution-processing](../execution-processing.md).
