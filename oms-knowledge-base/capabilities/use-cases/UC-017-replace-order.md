---
type: Use Case
title: "Replace a working order"
description: "The client changes the quantity or price of a working order; the venue confirms or refuses."
tags: [use-case, replace, amend, modify-order]
status: stable
updated: "2026-12-28T23:09:41Z"
id: "UC-017"
actors: [/capabilities/actors/trader.md, /capabilities/actors/client-system.md, /capabilities/actors/venue.md]
capability: "/capabilities/order-replace.md"
---
# UC-017 Replace a working order

The client changes the quantity or price of a working order; the venue confirms or refuses.

Capability: [order-replace](../order-replace.md). Actors: [Trader](../actors/trader.md), [Client System](../actors/client-system.md), [Venue](../actors/venue.md).

## Preconditions

- The order is LIVE (a market order may also be UNACK), and no cancel or replace is pending on it.

## Main Flow

1. The client sends `OrderReplaceRequestCmd` with a new `orderQty`, a new `price`, or both.
2. The OMS marks the replace of a market order as pending (PMOD), and the venue sees it on `oms_orders`.
3. The venue confirms with `OrderReplaceCmd`; the new values apply.

## Alternative Flows

- The venue refuses with `OrderCancelRejectCmd`: the order keeps its values and a notice says why.
- The new price is worse than the limit of the client order: the request is refused.
- A fill arrives while the replace is pending: it is applied. A quantity below what is filled is refused by the venue.
- The order is a client order: a new quantity applies at once; a new price is asked of its open market orders and applies unless one that is still working refuses it.

## Postconditions

- The order works with its new values, or with its old ones and the refusal recorded.

## Requirements

- [FR-036 Replace (amend) orders](../functional-requirements/FR-036-replace-orders.md)
- [FR-059 Keep market orders within the client order's limit](../functional-requirements/FR-059-respect-client-limit.md)
