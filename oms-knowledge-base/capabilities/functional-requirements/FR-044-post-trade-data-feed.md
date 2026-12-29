---
aliases: [functional-requirements/FR-044-post-trade-data-feed]
type: Requirement
title: "Feed post-trade analytics"
description: "OMS events feed an analytics platform for reporting, transaction cost analysis and operational insight, outside the OMS."
tags: [functional, post-trade-analytics, reporting, tca, record-keeping]
status: draft
updated: "2026-12-28T23:02:11Z"
id: "FR-044"
priority: "could"
implementation: "not-implemented"
capability: "/capabilities/post-trade-analytics.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "/domain/concepts/planned-allocation-and-booking.md"
---
# Feed post-trade analytics

An analytics platform outside the OMS receives the order and execution events and answers questions about
past trading: transaction reporting, record keeping, best execution, reconciliation and operational
figures.

- The OMS publishes facts. The platform never reads the OMS database.
- A correction arrives as a new event; earlier ones are not changed.

Not built. The outline is in [Planned Allocation and Booking](../../domain/concepts/planned-allocation-and-booking.md).

Capability: [post-trade-analytics](../post-trade-analytics.md).
