---
aliases: [functional-requirements/FR-008-confirm-cancel]
type: Requirement
title: "Apply market cancels"
description: "An OrderCancelCmd moves a LIVE order to CXL with cancelState CXL, sets leavesQty to 0 and keeps cumQty."
tags: [functional, order-cancellation, cancel, unsolicited-cancel]
status: stable
updated: "2026-12-28T23:10:26Z"
id: "FR-008"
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
# Apply market cancels

Whether or not a cancel was requested, a market cancel closes the open quantity: state CXL,
cancelState CXL, `leavesQty` = 0, `cumQty` unchanged. The client's `text` and the `rejectReason`
are not touched. Refused on an order that is not LIVE, also on UNACK. Event `CXL`.

Capability: [order-cancellation](../order-cancellation.md).
