---
type: Requirement
title: "Cancel a client order through its market orders"
description: "Cancelling a client order asks each of its open market orders to cancel, and the client order is cancelled only when none is left open."
tags: [functional, client-order, cancel, fan-out, order-tree]
status: stable
updated: "2026-12-28T23:36:31Z"
id: "FR-073"
priority: "must"
implementation: "implemented"
capability: "/capabilities/client-order-working.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/tree/FanOutToChildrenTask.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/tree/PendingRequestResolver.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ClientCancelFanOutIntegrationTest.java"
---
# Cancel a client order through its market orders

Cancelling a client order asks each of its open market orders to cancel, and the client order is cancelled only when none is left open.

- **Given** a client order with open market orders,
- **when** its cancel is requested,
- **then** each open market order is asked to cancel, and the client order becomes CXL when the last answer leaves none open.

If a cancel is refused and a market order stays open, the client order stays LIVE with its cancel marked as rejected. If the market orders filled it completely meanwhile, it stays FILLED and its cancel is marked as rejected too. Without an open market order the cancel applies at once.

Capability: [client-order-working](../client-order-working.md).
