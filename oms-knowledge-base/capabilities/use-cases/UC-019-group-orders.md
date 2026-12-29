---
type: Use Case
title: "Group client orders into a market order (planned)"
description: "Many small client orders are worked as one market order, and its fills are shared among them. Not built: a market order can have only one client order today."
tags: [use-case, bulk-order, rebalance, allocation, planned]
status: draft
updated: "2026-12-28T23:22:01Z"
id: "UC-019"
actors: [/capabilities/actors/trader.md]
capability: "/capabilities/order-grouping.md"
---
# UC-019 Group client orders into a market order (planned)

Many small client orders are worked as one market order, and its fills are shared among them. Not built: a market order can have only one client order today.

Capability: [order-grouping](../order-grouping.md). Actors: [Trader](../actors/trader.md).

## Preconditions

- At least two client orders with the same instrument, side, order type and price are LIVE, with nothing placed yet.

## Main Flow

1. The trader groups the client orders under one market order.
2. The market order is sent to the venue.
3. Each fill is shared among the client orders in proportion to their quantities.

## Alternative Flows

- A client order in the group is to be cancelled: the cancel goes through the group.

## Postconditions

- Each client order shows its share of the fills.

## Requirements

- [FR-039 Group client orders for the market](../functional-requirements/FR-039-group-client-orders.md)
- [FR-040 Allocate grouped fills back to client orders](../functional-requirements/FR-040-allocate-group-fills.md)
