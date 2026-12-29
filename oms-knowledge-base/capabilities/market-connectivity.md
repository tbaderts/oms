---
type: Capability
title: "Market Connectivity"
description: "Connecting the OMS to real venues over FIX in place of the simulator. Planned, not built."
tags: [fix, exchange, venue, market-access, connectivity, planned]
status: draft
updated: "2026-12-28T23:02:15Z"
maturity: "planned"
commands: []
features: []
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:15Z" }
sources:
  - resource: "/architecture/context/market-adapter.md"
---
# Market Connectivity

Nothing is built. Today the [exchange simulator](exchange-simulation.md) is the only venue.

## What market connectivity will do

A separate adapter takes the place of the simulator, with the same Kafka contract. It reads market orders from
`oms_orders`, sends them to the venue over FIX, and turns the answers of the venue into commands. The OMS stays
the system of record for the order.

## Actors and use cases of market connectivity

- [UC-030 Trade on a real venue (planned)](use-cases/UC-030-trade-on-a-real-venue-planned.md): [Venue](actors/venue.md)

## Requirements of market connectivity

- [FR-101 Exchange orders with a real venue over FIX](functional-requirements/FR-101-exchange-orders-with-a-real-venue-over-fix.md)

## Interfaces and details of market connectivity

- [Market Adapter](../architecture/context/market-adapter.md): the plan
- [Message API](../domain/interfaces/message-api.md)

## Known gaps of market connectivity

- To settle before a venue is connected: cancel an order at the venue before it expires (TD-28), and authenticate the `commands` topic (TD-15).
