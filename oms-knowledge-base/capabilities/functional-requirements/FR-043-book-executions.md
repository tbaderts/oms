---
aliases: [functional-requirements/FR-043-book-executions]
type: Requirement
title: "Book executions downstream"
description: "Executions are booked in the downstream booking system through a booking adapter, with retries and reconciliation."
tags: [functional, booking-integration, back-office, settlement]
status: draft
updated: "2026-12-28T23:02:11Z"
id: "FR-043"
priority: "should"
implementation: "not-implemented"
capability: "/capabilities/booking-integration.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "/domain/concepts/planned-allocation-and-booking.md"
---
# Book executions downstream

Every applied fill is booked once in the booking system, by an adapter outside the OMS that reads
`oms_order_executions`.

- A repeat is recognised by `(orderId, execId, orderVersion)`.
- A fill is booked, a bust cancels its booking, and a correction replaces it.
- Each booking has a reference derived from the fill. Before a retry the adapter looks it up, so an
  unclear answer never books twice.
- The state of a booking is kept outside the OMS.

Not built. The design is in [Planned Allocation and Booking](../../domain/concepts/planned-allocation-and-booking.md).

Capability: [booking-integration](../booking-integration.md).
