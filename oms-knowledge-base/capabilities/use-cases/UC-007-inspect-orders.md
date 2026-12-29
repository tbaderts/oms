---
type: Use Case
title: "Search and inspect orders"
description: "A user finds orders or executions with filters and looks at an order, its tree, its history and its fills."
tags: [use-case, search, find-orders, order-status]
status: stable
updated: "2026-12-28T23:27:55Z"
id: "UC-007"
actors: [/capabilities/actors/trader.md, /capabilities/actors/operations-user.md]
capability: "/capabilities/order-query.md"
---
# UC-007 Search and inspect orders

A user finds orders or executions with filters and looks at an order, its tree, its history and its fills.

Capability: [order-query](../order-query.md). Actors: [Trader](../actors/trader.md), [Operations User](../actors/operations-user.md).

## Preconditions

- The user is signed in and entitled to the accounts.

## Main Flow

1. The user searches orders or executions with filters, paging and sorting.
2. The user opens one order, or the client order with its market orders.
3. The user reads the order's events, its notices and its fills.
4. The UI builds its columns and filters from the entity metadata.

## Alternative Flows

- A filter names an unknown field or has an unreadable number: that filter is ignored.
- The order does not exist or belongs to an account the user may not see: the answer is `404`. For the events and
  the command log, a user entitled to all accounts gets an empty list instead.

## Postconditions

- The user has the order, its history and its fills.

## Requirements

- [FR-018 Search orders with dynamic filters](../functional-requirements/FR-018-search-orders.md)
- [FR-019 Describe entities for the UI](../functional-requirements/FR-019-describe-entities.md)
- [FR-053 Read the event log of an order](../functional-requirements/FR-053-read-order-history.md)
- [FR-054 Serve fills with the order as of each fill](../functional-requirements/FR-054-serve-fills-with-order.md)
- [FR-076 Read an order and its tree](../functional-requirements/FR-076-read-an-order-and-its-tree.md)
- [FR-077 Search executions](../functional-requirements/FR-077-search-executions.md)
- [FR-079 Keep notices on an order](../functional-requirements/FR-079-keep-notices-on-an-order.md)
