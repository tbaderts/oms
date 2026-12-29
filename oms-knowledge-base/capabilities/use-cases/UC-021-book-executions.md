---
type: Use Case
title: "Book executions downstream (planned)"
description: "Fills are booked in the back-office booking system from the events of the OMS. Not built."
tags: [use-case, back-office, settlement, booking, planned]
status: draft
updated: "2026-12-28T23:02:13Z"
id: "UC-021"
actors: [/capabilities/actors/downstream-system.md]
capability: "/capabilities/booking-integration.md"
---
# UC-021 Book executions downstream (planned)

Fills are booked in the back-office booking system from the events of the OMS. Not built.

Capability: [booking-integration](../booking-integration.md). Actors: [Downstream System](../actors/downstream-system.md).

## Preconditions

- The booking adapter reads `oms_order_executions`.

## Main Flow

1. The adapter reads each fill with the order as it was after it.
2. It books the fill under a reference derived from it.

## Alternative Flows

- A fill arrives twice: the booking exists, so nothing is booked.
- A fill is busted or corrected: its booking is cancelled or replaced.
- The adapter lost records: an operator asks the OMS to publish them again.

## Postconditions

- Every fill that still counts is booked once.

## Requirements

- [FR-043 Book executions downstream](../functional-requirements/FR-043-book-executions.md)
- [FR-102 Republish events from the event log](../functional-requirements/FR-102-republish-events-from-the-event-log.md)
