---
aliases: [functional-requirements/FR-013-apply-fills]
type: Requirement
title: "Apply fills to LIVE orders"
description: "An ExecutionCreateCmd for a LIVE order adds lastQty to cumQty, recomputes leavesQty, keeps the order LIVE or moves it to FILLED, and records PARTIAL_FILL or FILL."
tags: [functional, execution-processing, fill, partial-fill, average-price]
status: stable
updated: "2026-12-28T23:02:11Z"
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
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/VenueFactRefusalIntegrationTest.java"
---
# Apply fills to LIVE orders

A fill needs an `orderId`, an `execId`, the instrument, a positive `lastQty` and `lastPx`, and an order
that is LIVE. A fill that arrives before the acknowledgement, or that would exceed `orderQty`, is
refused.

- `cumQty` rises by `lastQty`; `leavesQty` = `orderQty` − `cumQty`.
- The order is FILLED when `leavesQty` is 0, else it stays LIVE.
- `avgPx` = Σ(`lastQty` × `lastPx`) ÷ `cumQty` over the applied fills, with 8 decimals, HALF_EVEN.

The execution and the order are stored in one transaction.

Capability: [execution-processing](../execution-processing.md).
