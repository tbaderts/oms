---
type: Requirement
title: "Roll market order changes up to the client order"
description: "A fill, reject, cancel, expiry, bust or correction of a market order updates its client order's quantities, average price and state in the same transaction."
tags: [functional, client-order, fills, average-price, order-tree]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-072"
priority: "must"
implementation: "implemented"
capability: "/capabilities/client-order-working.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/tree/RippleToParentTask.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/tree/ParentEffects.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderTreeRippleIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ExecutionTreeRippleIntegrationTest.java"
---
# Roll market order changes up to the client order

A fill, reject, cancel, expiry, bust or correction of a market order updates its client order's quantities, average price and state in the same transaction.

- **Given** a market order placed from a client order,
- **when** it is filled, rejected, cancelled, expired, busted or corrected,
- **then** the client order's quantities, average price and state follow in the same transaction, with their own event.

The rules per change are in [Order Tree](../../domain/concepts/order-tree.md).

Capability: [client-order-working](../client-order-working.md).
