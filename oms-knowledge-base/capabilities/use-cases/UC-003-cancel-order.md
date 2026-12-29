---
type: Use Case
title: "Cancel a working order"
description: "The client asks to cancel a working order; the venue confirms or refuses, and the OMS records each step."
tags: [use-case, cancel, pull-order]
status: stable
updated: "2026-12-28T23:09:41Z"
id: "UC-003"
actors: [/capabilities/actors/trader.md, /capabilities/actors/client-system.md, /capabilities/actors/venue.md]
capability: "/capabilities/order-cancellation.md"
---
# UC-003 Cancel a working order

The client asks to cancel a working order; the venue confirms or refuses, and the OMS records each step.

Capability: [order-cancellation](../order-cancellation.md). Actors: [Trader](../actors/trader.md), [Client System](../actors/client-system.md), [Venue](../actors/venue.md).

## Preconditions

- The order is LIVE with open quantity, and no cancel is pending on it (on a client order, no replace either).

## Main Flow

1. The client sends `OrderCancelRequestCmd`; the OMS marks the cancel as pending (PCXL).
2. The venue confirms with `OrderCancelCmd`; the order becomes CXL and nothing stays open.
3. Each step is recorded as an event and published.

## Alternative Flows

- The venue refuses with `OrderCancelRejectCmd`: the order keeps working and a notice says why.
- A cancel is already pending, or the order is not LIVE: the request is refused.
- The order is a client order with open market orders: each of them is asked to cancel, and the client order becomes CXL when none is left open.
- Two commands reach the order at the same time: the second waits for the first and is judged against the new state.

## Postconditions

- The order is CXL with nothing open, or still LIVE with the cancel rejected.

## Requirements

- [FR-007 Accept cancel requests](../functional-requirements/FR-007-request-cancel.md)
- [FR-008 Apply market cancels](../functional-requirements/FR-008-confirm-cancel.md)
- [FR-009 Apply cancel rejects](../functional-requirements/FR-009-reject-cancel-request.md)
- [FR-010 Ignore redelivered commands](../functional-requirements/FR-010-deduplicate-lifecycle-commands.md)
- [FR-073 Cancel a client order through its market orders](../functional-requirements/FR-073-cancel-a-client-order-through-its-market-orders.md)
- [NFR-002 Concurrency on orders](../non-functional-requirements/NFR-002-optimistic-concurrency.md)
