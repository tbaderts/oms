---
type: Capability
title: "Post-Trade Analytics"
description: "Reporting, best-execution checks and trade cost analysis on an own platform that the OMS feeds with its events. Planned, not built."
tags: [analytics, reporting, post-trade, best-execution, tca, record-keeping, planned]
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
# Post-Trade Analytics

Not built. Questions about past trading belong to a platform behind the OMS, so that they do not slow it down.

## What post-trade analytics will cover

Reporting, record keeping, best execution and trade cost analysis. The OMS publishes facts as events, and the
platform never reads its database.

## Actors and use cases of post-trade analytics

- [UC-022 Analyse post-trade data (planned)](use-cases/UC-022-analyse-post-trade.md): [Downstream System](actors/downstream-system.md)

## Requirements of post-trade analytics

- [FR-044 Feed post-trade analytics](functional-requirements/FR-044-post-trade-data-feed.md)

## Interfaces and details of post-trade analytics

- [Planned Allocation and Booking](../domain/concepts/planned-allocation-and-booking.md): the contract between the OMS and the platform
- [Retention and Archive](../architecture/concepts/retention-and-archive.md): what the OMS itself keeps

## Known gaps of post-trade analytics

- Nothing is built but the event topics it will read.
