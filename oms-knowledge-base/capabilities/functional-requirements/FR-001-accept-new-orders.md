---
aliases: [functional-requirements/FR-001-accept-new-orders]
type: Requirement
title: "Accept new orders"
description: "A new order received over REST or Kafka gets an OMS order id and waits for the venue in state UNACK with its whole quantity open."
tags: [functional, order-capture, new-order, create]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-001"
priority: "must"
implementation: "implemented"
capability: "/capabilities/order-capture.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/command/OrderCreateCommandProcessor.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/command/tasks/AssignOrderIdTask.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/command/tasks/SetOrderStateTask.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/api/CommandControllerWebMvcTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/config/CommandListenerTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/command/tasks/SetOrderStateTaskTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderLifecycleIntegrationTest.java"
---
# Accept new orders

A new order arrives as an `OrderCreateCmd`, on `POST /api/command/execute` or on the `commands` topic.
The OMS validates it, gives it an `orderId`, moves it from NEW to UNACK, sets `cumQty` to 0 and
`leavesQty` to `orderQty`, and stores it. REST answers `201` with the new `orderId`.

A client order (`leg` CLI) becomes LIVE instead and stays in the OMS
([FR-070](FR-070-hold-client-orders-in-the-oms.md)).

Capability: [order-capture](../order-capture.md).
