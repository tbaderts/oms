---
type: Requirement
title: "Exchange orders with a real venue over FIX"
description: "Market orders go to a real venue over FIX, and its execution reports come back as commands."
tags: [functional, fix, exchange, venue, connectivity]
status: draft
updated: "2026-12-28T23:02:11Z"
id: "FR-101"
priority: "could"
implementation: "not-implemented"
capability: "/capabilities/market-connectivity.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "/architecture/context/market-adapter.md"
---
# Exchange orders with a real venue over FIX

Market orders go to a real venue over FIX, and its execution reports come back as commands.

- **Given** a connected venue,
- **when** a market order is published on `oms_orders`,
- **then** an adapter sends it to the venue over FIX and turns the execution reports into commands.

Not built. The plan is in [Market Adapter](../../architecture/context/market-adapter.md).

Capability: [market-connectivity](../market-connectivity.md).
