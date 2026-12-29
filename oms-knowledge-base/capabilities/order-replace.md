---
aliases: [domain/concepts/order-replace, oms-concepts/order-replace]
type: Capability
title: "Order Replace"
description: "Changing the quantity or price of a working order (amend, modify, FIX cancel/replace): the venue confirms or refuses; a client order can change by itself."
tags: [replace, amend, modify-order, change-price, change-quantity, order-tree]
status: stable
updated: "2026-12-28T23:17:43Z"
maturity: "partial"
commands: ["OrderReplaceRequestCmd", "OrderReplaceCmd"]
features: ["openapi:/execute"]
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/OrderLifecycleCommandProcessor.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/LifecycleAction.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/tasks/ValidateLifecycleActionTask.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/lifecycle/OrderLifecycleCommandProcessorTest.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/tree/PendingRequestResolver.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/MarketOrderReplaceIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ClientReplaceIntegrationTest.java"
---
# Order Replace

A working order can get a new `orderQty`, a new `price`, or both. Other fields cannot be changed.

## How a market order is replaced

- **Request.** `OrderReplaceRequestCmd` sets `cancelState` PMOD and keeps the wanted values as `pendingOrderQty`
  and `pendingPrice`. The order goes on working with its old values.
- **Confirmed.** `OrderReplaceCmd` makes the pending values the order's own. A quantity equal to what is
  filled makes the order FILLED.
- **Refused by the venue.** `OrderCancelRejectCmd` drops the pending values; the notice says why.
- **Refused by the OMS:** a quantity below what is filled, a request that changes nothing, a second request
  while one is pending, or a price on an order type without one.
- **Placed from a client order:** an increase must fit the client's unplaced quantity, and a new price must
  keep to the client's limit.

## How a client order is replaced

- **Quantity:** applies at once, but never below what is placed or filled.
- **Price:** applies at once when no LIMIT or STOP_LIMIT market order is open. Otherwise these are asked first. A new price is
  refused while an open market order still waits for an answer of its own.
- The rules are in [Order Tree Handling](../domain/concepts/order-tree.md#replacing-a-client-order).

## Actors and use cases of order replace

- [UC-017 Replace a working order](use-cases/UC-017-replace-order.md): [Trader](actors/trader.md), [Client System](actors/client-system.md), [Venue](actors/venue.md)

## Requirements of order replace

- [FR-036 Replace (amend) orders](functional-requirements/FR-036-replace-orders.md)
- [FR-059 Keep market orders within the client order's limit](functional-requirements/FR-059-respect-client-limit.md)

## Interfaces and details of order replace

- [Command API](../domain/interfaces/command-api.md)
- [Message API](../domain/interfaces/message-api.md)
- [Order Tree Handling](../domain/concepts/order-tree.md): the rules between client and market orders
- [Order Lifecycle](../domain/concepts/order-lifecycle.md): states and transitions
- [Order State](../domain/model/order-state.md)

## Known gaps of order replace

- **Pre-trade limits are not checked** (TD-25): a replace that raises quantity or price can take an account past its limits.
- Only `orderQty` and `price`. There is no new `clOrdId` per replace, so no `origClOrdId` chain.
- The UI has no screen for a replace.
