---
type: Capability
title: "Working Client Orders"
description: "Holding a client's order in the OMS and working it in the market in pieces: placing market orders from it, and rolling their fills, rejects and cancels up to it."
tags: [client-order, care-order, placement, slice, parent-order, order-tree]
status: stable
updated: "2026-12-28T23:27:55Z"
maturity: "implemented"
commands: ["OrderPlaceCmd"]
features: ["openapi:/execute"]
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:14Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/place/OrderPlaceCommandProcessor.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/tree/RippleToParentTask.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/tree/FanOutToChildrenTask.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/tree/ClientLimit.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderPlaceIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderTreeRippleIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ClientCancelFanOutIntegrationTest.java"
---
# Working Client Orders

A client order is the client's instruction. The desk keeps it in the OMS and sends it to the market in one or
more market orders, at times and sizes it chooses.

## How a client order is worked

- **Create.** An order with `leg` CLI is LIVE at once. No venue ever works it.
- **Place.** `OrderPlaceCmd` creates a market order for a part of the open quantity. More than the unplaced
  quantity is refused, and so is a price or order type that is worse than the client's limit.
- **Fills roll up.** Each fill of a market order also changes the client order: its executed quantity, its
  average price, and FILLED when nothing is left.
- **Quantity comes back.** When the venue rejects or cancels a market order, or it expires, its open
  quantity can be placed again.
- **Cancel and price changes go down.** They are passed on to the open market orders, and the client order
  follows when the last one has answered.

Each command is applied to the client order and its market orders in one transaction under one lock, so they
always agree. REST answers a placement with `201` and the id of the market order.

## Actors and use cases of working client orders

- [UC-025 Work a client order with market orders](use-cases/UC-025-work-a-client-order-with-market-orders.md): [Trader](actors/trader.md)

## Requirements of working client orders

- [FR-070 Hold client orders in the OMS](functional-requirements/FR-070-hold-client-orders-in-the-oms.md)
- [FR-071 Place market orders from a client order](functional-requirements/FR-071-place-market-orders-from-a-client-order.md)
- [FR-059 Keep market orders within the client order's limit](functional-requirements/FR-059-respect-client-limit.md)
- [FR-072 Roll market order changes up to the client order](functional-requirements/FR-072-roll-market-order-changes-up-to-the-client-order.md)
- [FR-073 Cancel a client order through its market orders](functional-requirements/FR-073-cancel-a-client-order-through-its-market-orders.md)

## Interfaces and details of working client orders

- [Order Tree Handling](../domain/concepts/order-tree.md): the rules between client and market orders
- [Command API](../domain/interfaces/command-api.md)
- [Order Quantities](../domain/model/order-quantities.md): placed, open and executed quantity
- [Order Cancellation](order-cancellation.md)
- [Order Replace](order-replace.md)

## Known gaps of working client orders

- Two levels only: a market order cannot be split again.
- A market order belongs to one client order; several client orders in one market order are [Order Grouping](order-grouping.md), not built.
- Closing a live market order by hand (`OrderCloseCmd`) does not give its open quantity back to the client order.
- The UI has no screen for placing. A trader needs an API client.
