---
aliases: [functional-requirements/FR-036-replace-orders]
type: Requirement
title: "Replace (amend) orders"
description: "A client can change the quantity or price of a working order; the change is confirmed or refused by the market."
tags: [functional, order-replace]
status: draft
updated: "2026-12-28T11:47:37Z"
id: "FR-036"
priority: "should"
implementation: "partial"
capability: "/capabilities/order-replace.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "/domain/concepts/order-replace.md"
  - resource: "repo:oms-contracts/src/main/avro/CancelState.avsc"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/LifecycleAction.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/tasks/ApplyLifecycleActionTask.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/tree/PendingRequestResolver.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/MarketOrderReplaceIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ClientReplaceIntegrationTest.java"
---
# Replace (amend) orders

`OrderReplaceRequestCmd` changes a working order's `orderQty`, `price` or both (SPEC-0023). A market
order goes PMOD with the pending values until the venue confirms (`OrderReplaceCmd`) or refuses
(`OrderCancelRejectCmd`). A client order's quantity changes at once; its price is asked of its open
market orders and applies only if every one accepts. The price of a market order placed from a client
order keeps to the client order's limit ([FR-059](FR-059-respect-client-limit.md)).

**Partial:** other fields and the `clOrdId`/`origClOrdId` chain are not built.

Capability: [order-replace](../order-replace.md).
