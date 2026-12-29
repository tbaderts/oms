---
type: Use Case
title: "Work orders in the admin UI"
description: "A user follows orders and executions in the web UI, looks into an order, and enters new ones."
tags: [use-case, ui, order-entry, blotter, order-detail]
status: stable
updated: "2026-12-28T23:16:14Z"
id: "UC-011"
actors: [/capabilities/actors/trader.md, /capabilities/actors/operations-user.md]
capability: "/capabilities/admin-ui.md"
---
# UC-011 Work orders in the admin UI

A user follows orders and executions in the web UI, looks into an order, and enters new ones.

Capability: [admin-ui](../admin-ui.md). Actors: [Trader](../actors/trader.md), [Operations User](../actors/operations-user.md).

## Preconditions

- The UI reaches oms-core, the streaming service and the identity provider.
- The user is signed in (UC-023).

## Main Flow

1. The user opens the Orders or the Executions tab, live or as history, and sets columns and filters.
2. The user opens an order: its details, its history of events and refused commands, and its executions. In an open detail
   the fields and executions follow the stream; the history is read again with Refresh.
3. A trader enters a new order in the Order Entry tab and gets its id.
4. An operator looks after stuck messages in the Outbox and Dead letters tabs (UC-024).

## Alternative Flows

- A field of the ticket is invalid: it is marked and nothing is sent.
- The order is refused, or the answer does not arrive: the ticket shows it and keeps the entries. A retry cannot create the order twice.
- The user returns later: the filters and columns are still there.

## Postconditions

- The user has seen the orders, and a new order carries the user as its sender.

## Requirements

- [FR-031 Show a live blotter](../functional-requirements/FR-031-live-blotter.md)
- [FR-032 Build columns and filters from the metamodel](../functional-requirements/FR-032-metamodel-driven-grid.md)
- [FR-082 Enter an order in the UI](../functional-requirements/FR-082-enter-an-order-in-the-ui.md)
- [FR-083 Show an order's history and executions](../functional-requirements/FR-083-show-an-orders-history-and-executions.md)
- [FR-084 Keep open details live](../functional-requirements/FR-084-keep-open-details-live.md)
- [FR-085 Remember blotter filters](../functional-requirements/FR-085-remember-blotter-filters.md)
- [NFR-025 Readable contrast in the UI](../non-functional-requirements/NFR-025-readable-contrast-in-the-ui.md)
