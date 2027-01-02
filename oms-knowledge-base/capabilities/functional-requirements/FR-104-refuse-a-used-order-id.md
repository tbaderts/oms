---
type: Requirement
title: "Refuse a used order id"
description: "A create that brings the order id of a current or archived order is refused for good, and the first order is unchanged."
tags: [functional, order-capture, order-id, idempotence]
status: stable
updated: "2027-01-02T06:10:00Z"
id: "FR-104"
priority: "must"
implementation: "implemented"
capability: "/capabilities/order-capture.md"
generated: { by: claude-code/claude-opus-5-6, at: "2027-01-02T06:10:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/command/UsedOrderIds.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/command/tasks/PersistOrderTask.java"
  - resource: "repo:oms-core/src/main/resources/db/changelog/040-order-id-used-once.yaml"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderIdReuseIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ArchivedOrderIdIntegrationTest.java"
---
# Refuse a used order id

A create may bring its own `orderId`. The OMS accepts it only if no order has had it before.

- **Given** an order, still stored or already archived,
- **when** a create with its `orderId` and another `clOrdId` arrives,
- **then** the create is refused with a reason that names the `orderId`, and the order is unchanged. Over Kafka the
  refusal is acknowledged, so the partition moves on.

Of two creates that bring the same new `orderId` at the same time, one is applied and the other refused. A create
without an `orderId` gets a generated one.

The keys behind it are on [Idempotence](../../architecture/concepts/idempotence.md#identities-and-keys-by-layer).

Capability: [order-capture](../order-capture.md).
