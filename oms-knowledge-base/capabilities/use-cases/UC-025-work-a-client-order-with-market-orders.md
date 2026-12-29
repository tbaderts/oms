---
type: Use Case
title: "Work a client order with market orders"
description: "A trader places a client's order in the market in one or more pieces, and the client order collects their fills."
tags: [use-case, care-order, slice, placement]
status: stable
updated: "2026-12-28T23:02:13Z"
id: "UC-025"
actors: [/capabilities/actors/trader.md]
capability: "/capabilities/client-order-working.md"
---
# UC-025 Work a client order with market orders

A trader places a client's order in the market in one or more pieces, and the client order collects their fills.

Capability: [client-order-working](../client-order-working.md). Actors: [Trader](../actors/trader.md).

## Preconditions

- The client order is LIVE, and no cancel or replace is pending on it.
- The trader has the role `oms-trader`.

## Main Flow

1. The trader sends `OrderPlaceCmd` with a quantity, and a price or order type if it differs.
2. The OMS creates a market order and sends it to the venue; the placed quantity of the client order rises.
3. Each fill of the market order also counts on the client order.
4. The trader places more, until the client order is FILLED.

## Alternative Flows

- The quantity is more than what is left, or the price is worse than the client's limit: the placement is refused.
- The venue rejects or cancels a market order: its open quantity can be placed again.
- The client cancels: each open market order is asked to cancel.

## Postconditions

- The client order shows the total and the average price of its market orders' fills.

## Requirements

- [FR-070 Hold client orders in the OMS](../functional-requirements/FR-070-hold-client-orders-in-the-oms.md)
- [FR-071 Place market orders from a client order](../functional-requirements/FR-071-place-market-orders-from-a-client-order.md)
- [FR-059 Keep market orders within the client order's limit](../functional-requirements/FR-059-respect-client-limit.md)
- [FR-072 Roll market order changes up to the client order](../functional-requirements/FR-072-roll-market-order-changes-up-to-the-client-order.md)
- [FR-073 Cancel a client order through its market orders](../functional-requirements/FR-073-cancel-a-client-order-through-its-market-orders.md)
