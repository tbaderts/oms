---
aliases: [functional-requirements/FR-009-reject-cancel-request]
type: Requirement
title: "Apply cancel rejects"
description: "An OrderCancelRejectCmd on an order with a pending cancel sets cancelState REJ, stores the reason and keeps the order's state."
tags: [functional, order-cancellation, cancel-reject, too-late]
status: stable
updated: "2026-12-28T23:10:26Z"
id: "FR-009"
priority: "must"
implementation: "implemented"
capability: "/capabilities/order-cancellation.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/OrderLifecycleCommandProcessor.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/LifecycleAction.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/tasks/ValidateLifecycleActionTask.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/tasks/ApplyLifecycleActionTask.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/lifecycle/OrderLifecycleCommandProcessorTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ExchangeWorkflowIntegrationTest.java"
---
# Apply cancel rejects

Refused when no cancel is pending (including after an earlier cancel reject). Event `CXL_REJ`.
An order that expired while its cancel was pending still records the reject.

While a replace is pending, the same command refuses the replace ([FR-036](FR-036-replace-orders.md)).

Capability: [order-cancellation](../order-cancellation.md).
