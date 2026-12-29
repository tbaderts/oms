---
type: Use Case
title: "Trade on a real venue (planned)"
description: "Market orders reach a real venue over FIX and its answers come back to the OMS. Not built."
tags: [use-case, fix, exchange, connectivity, planned]
status: draft
updated: "2026-12-28T23:02:13Z"
id: "UC-030"
actors: [/capabilities/actors/venue.md]
capability: "/capabilities/market-connectivity.md"
---
# UC-030 Trade on a real venue (planned)

Market orders reach a real venue over FIX and its answers come back to the OMS. Not built.

Capability: [market-connectivity](../market-connectivity.md). Actors: [Venue](../actors/venue.md).

## Preconditions

- A FIX session with the venue is open.

## Main Flow

1. The adapter reads a market order from `oms_orders` and sends it to the venue.
2. The venue answers with execution reports.
3. The adapter turns each report into a command for the OMS.

## Alternative Flows

- The session breaks: missed messages are exchanged when it is open again.

## Postconditions

- The order in the OMS has the state it has at the venue.

## Requirements

- [FR-101 Exchange orders with a real venue over FIX](../functional-requirements/FR-101-exchange-orders-with-a-real-venue-over-fix.md)
