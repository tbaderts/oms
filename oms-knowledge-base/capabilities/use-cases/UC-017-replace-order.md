---
type: Use Case
title: "Replace a working order"
description: "The client amends a working order's quantity or price (FIX OrderCancelReplaceRequest); a client order's price change fans out to its market orders (SPEC-0023)."
tags: [use-case, replace]
status: draft
updated: "2026-12-28T10:17:00Z"
id: "UC-017"
actors: [/capabilities/actors/trader.md, /capabilities/actors/client-system.md, /capabilities/actors/venue.md]
capability: "/capabilities/order-replace.md"
---
# UC-017 Replace a working order

The client amends a working order's quantity or price (FIX OrderCancelReplaceRequest). Built for
quantity and price (SPEC-0023).

Capability: [order-replace](../order-replace.md). Actors: [Trader](../actors/trader.md), [Client System](../actors/client-system.md), [Venue](../actors/venue.md).

## Preconditions

- The order is LIVE (a market order may also be UNACK), and no cancel or replace is pending on it.

## Main Flow

1. The client sends `OrderReplaceRequestCmd` with a new `orderQty`, `price`, or both.
2. **A market order:** the OMS marks the replace pending (PMOD with the pending values), and the venue
   sees it on the orders topic.
3. The venue confirms (`OrderReplaceCmd`); the OMS applies the new quantity and price and records
   `REPLACE`.

## Alternative Flows

- **The venue refuses** (`OrderCancelRejectCmd` while PMOD): the order keeps its old terms, cancelState
  REJ, `REPLACE_REJ`.
- **The price of a placed market order goes beyond its client order's limit:** the OMS refuses the
  request, and nothing changes (SPEC-0178).
- **A fill arrives while the replace is pending:** it is booked; the confirmed quantity is never below
  what is filled (the venue refuses such a replace).
- **A client order's quantity:** applies at once, never below its placed or executed quantity.
- **A client order's price, with open market orders:** each is asked; the client takes the price only
  if every one accepts, otherwise it keeps its price with cancelState REJ.

## Postconditions

- The order works with its new terms, or with its old ones and the refusal recorded.

## Requirements

- [FR-036](../functional-requirements/FR-036-replace-orders.md)
- [FR-059](../functional-requirements/FR-059-respect-client-limit.md)
