---
type: Use Case
title: "Acknowledge an order at the venue"
description: "The venue confirms it has the order, and the OMS marks it as working."
tags: [use-case, acknowledge, ack]
status: stable
updated: "2026-12-28T23:02:13Z"
id: "UC-002"
actors: [/capabilities/actors/venue.md]
capability: "/capabilities/order-acceptance.md"
---
# UC-002 Acknowledge an order at the venue

The venue confirms it has the order, and the OMS marks it as working.

Capability: [order-acceptance](../order-acceptance.md). Actors: [Venue](../actors/venue.md).

## Preconditions

- The order is UNACK.

## Main Flow

1. The venue sends `OrderAcceptCmd`.
2. The OMS moves the order to LIVE, records when the answer arrived and appends the event.
3. The relay publishes the LIVE order.

## Alternative Flows

- The same answer arrives again (same `commandId`): it is refused as a duplicate and nothing changes.
- The order is not UNACK: the answer is refused. Over Kafka it is kept for an operator (UC-024).

## Postconditions

- The order is LIVE and can be filled, replaced or cancelled.

## Requirements

- [FR-005 Move acknowledged orders to LIVE](../functional-requirements/FR-005-acknowledge-orders.md)
- [FR-006 Refuse invalid acknowledgements](../functional-requirements/FR-006-refuse-invalid-acceptance.md)
