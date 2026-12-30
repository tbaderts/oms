---
type: Capability
title: "Booking Integration"
description: "Booking every trade in the back-office system for settlement, from the events of the OMS. Planned, not built."
tags: [booking, back-office, back-office-settlement, settlement, post-trade, integration, planned]
status: draft
updated: "2026-12-28T23:02:15Z"
maturity: "planned"
commands: []
features: []
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "/domain/concepts/planned-allocation-and-booking.md"
relations:
  dependsOn: [/capabilities/event-publication.md]
---
# Booking Integration

Not built. An adapter will take the trades of the OMS to the booking system of the back office.

## What the booking adapter will do

It reads `oms_order_executions`, each fill with the order as it was after it. It books a fill, and follows when
the fill is busted or corrected. A repeated message must not be booked twice.

## Actors and use cases of booking integration

- [UC-021 Book executions downstream (planned)](use-cases/UC-021-book-executions.md): [Downstream System](actors/downstream-system.md)

## Requirements of booking integration

- [FR-043 Book executions downstream](functional-requirements/FR-043-book-executions.md)
- [FR-102 Republish events from the event log](functional-requirements/FR-102-republish-events-from-the-event-log.md)

## Interfaces and details of booking integration

- [Planned Allocation and Booking](../domain/concepts/planned-allocation-and-booking.md): the design of the adapter
- [Message API](../domain/interfaces/message-api.md)

## Known gaps of booking integration

- Nothing is built but the topic it will read.
- Messages cannot be published again from the event log (TD-23).
