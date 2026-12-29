---
type: Use Case
title: "Analyse post-trade data (planned)"
description: "An analytics platform outside the OMS collects its events for reports and trade analysis. Not built."
tags: [use-case, reporting, tca, best-execution, planned]
status: draft
updated: "2026-12-28T23:02:13Z"
id: "UC-022"
actors: [/capabilities/actors/downstream-system.md]
capability: "/capabilities/post-trade-analytics.md"
---
# UC-022 Analyse post-trade data (planned)

An analytics platform outside the OMS collects its events for reports and trade analysis. Not built.

Capability: [post-trade-analytics](../post-trade-analytics.md). Actors: [Downstream System](../actors/downstream-system.md).

## Preconditions

- The platform reads the event topics.

## Main Flow

1. The platform stores the events.
2. Analysts use them for transaction reports, best-execution checks and reconciliation.

## Alternative Flows

- An execution is corrected: the correction arrives as a new event, and the earlier one stays.

## Postconditions

- The analysts have the data without reading the OMS database.

## Requirements

- [FR-044 Feed post-trade analytics](../functional-requirements/FR-044-post-trade-data-feed.md)
