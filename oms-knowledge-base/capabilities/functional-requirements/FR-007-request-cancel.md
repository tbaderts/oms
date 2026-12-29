---
aliases: [functional-requirements/FR-007-request-cancel]
type: Requirement
title: "Accept cancel requests"
description: "An OrderCancelRequestCmd on a LIVE order with open quantity and no pending cancel sets cancelState PCXL, keeps the state and clears an earlier reject reason."
tags: [functional, order-cancellation, cancel, pending-cancel]
status: stable
updated: "2026-12-28T23:17:51Z"
id: "FR-007"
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
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ClientReplaceIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ClientCancelFanOutIntegrationTest.java"
---
# Accept cancel requests

A cancel request is refused on UNACK or terminal orders, on orders without open quantity, and when
a cancel is already pending. A client order also refuses it while its own replace is pending or one of its
open market orders awaits the venue's answer to a cancel or replace. A placed market order refuses it while a
cancel or replace is pending on its client order. On success `cancelState` becomes PCXL and the state stays; event `CXL_REQUEST`.

A cancel request on a client order goes to its open market orders. Without one, the client order is CXL at
once ([FR-073](FR-073-cancel-a-client-order-through-its-market-orders.md)).

Capability: [order-cancellation](../order-cancellation.md).
