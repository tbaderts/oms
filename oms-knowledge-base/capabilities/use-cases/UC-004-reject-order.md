---
type: Use Case
title: "Reject an order at the venue"
description: "The venue refuses an order; the OMS records the refusal and its reason, so the trader can see it."
tags: [use-case, reject, reject-reason]
status: stable
updated: "2026-12-28T23:02:13Z"
id: "UC-004"
actors: [/capabilities/actors/venue.md, /capabilities/actors/trader.md]
capability: "/capabilities/order-rejection.md"
---
# UC-004 Reject an order at the venue

The venue refuses an order; the OMS records the refusal and its reason, so the trader can see it.

Capability: [order-rejection](../order-rejection.md). Actors: [Venue](../actors/venue.md), [Trader](../actors/trader.md).

## Preconditions

- The order is UNACK or LIVE.

## Main Flow

1. The venue sends `OrderRejectCmd` with a reason.
2. The OMS moves the order to REJ, closes its open quantity, and stores the reason and a notice.
3. The trader sees the rejected order and the reason in the blotter.

## Alternative Flows

- The order is already final: the answer is refused. Over Kafka it is kept for an operator (UC-024).
- The order was placed from a client order: the client order stays LIVE and its quantity can be placed again.

## Postconditions

- The order is REJ with its reason recorded.

## Requirements

- [FR-011 Apply market rejects](../functional-requirements/FR-011-reject-orders.md)
- [FR-012 Expose the reject reason](../functional-requirements/FR-012-expose-reject-reason.md)
