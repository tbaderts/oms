---
type: Capability
title: "Order Grouping"
description: "Combining many small client orders (bulk order, rebalance) into one market order and sharing its fills among them. Planned, not built."
tags: [order-grouping, bulk-order, aggregation, execution-desk, rebalance, planned]
status: draft
updated: "2026-12-28T23:02:15Z"
maturity: "planned"
commands: []
features: []
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "/domain/concepts/planned-allocation-and-booking.md"
---
# Order Grouping

Not built. A rebalance creates many small orders for the same instrument. The desk wants to work them as one.

## What order grouping will do

The desk combines matching client orders into one market order, and each fill is shared among them.

## Why order grouping needs a new design

Today a client order has several market orders, never the other way round. The one root of a tree is what the
OMS locks, and it is the Kafka key. A market order with several client orders has no single root, so locking,
partitioning and `parentOrderId` need another answer.

## Actors and use cases of order grouping

- [UC-019 Group client orders into a market order (planned)](use-cases/UC-019-group-orders.md): [Trader](actors/trader.md)

## Requirements of order grouping

- [FR-039 Group client orders for the market](functional-requirements/FR-039-group-client-orders.md)
- [FR-040 Allocate grouped fills back to client orders](functional-requirements/FR-040-allocate-group-fills.md)

## Interfaces and details of order grouping

- [Planned Allocation and Booking](../domain/concepts/planned-allocation-and-booking.md): grouping and its open questions
- [Order Tree Handling](../domain/concepts/order-tree.md): the rules between client and market orders

## Known gaps of order grouping

- Nothing is built.
