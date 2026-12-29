---
aliases: [functional-requirements/FR-011-reject-orders]
type: Requirement
title: "Apply market rejects"
description: "An OrderRejectCmd on an UNACK or LIVE order moves it to REJ, closes the open quantity and stores the reason truncated to the column width."
tags: [functional, order-rejection, reject, venue]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-011"
priority: "must"
implementation: "implemented"
capability: "/capabilities/order-rejection.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/OrderLifecycleCommandProcessor.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/LifecycleAction.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/tasks/ValidateLifecycleActionTask.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/tasks/ApplyLifecycleActionTask.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/lifecycle/OrderLifecycleCommandProcessorTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ExchangeWorkflowIntegrationTest.java"
---
# Apply market rejects

Refused on terminal orders. A reject without text clears an earlier reason. The client's `text` is
never changed. Event `REJ`; no execution is created.

Capability: [order-rejection](../order-rejection.md).
