---
type: Requirement
title: "Place market orders from a client order"
description: "A trader can send part of a client order to the market; placing more than is left is refused."
tags: [functional, client-order, placement, slice, order-tree]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-071"
priority: "must"
implementation: "implemented"
capability: "/capabilities/client-order-working.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/place/OrderPlaceCommandProcessor.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/place/tasks/ValidatePlacementTask.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderPlaceIntegrationTest.java"
---
# Place market orders from a client order

A trader can send part of a client order to the market; placing more than is left is refused.

- **Given** a live client order,
- **when** a trader sends `OrderPlaceCmd` for a quantity,
- **then** a market order is created under it and its placed quantity rises; a quantity above the unplaced rest is refused and changes nothing.

The market order copies side, instrument and account from the client order. The limit it must keep is [FR-059](FR-059-respect-client-limit.md).

Capability: [client-order-working](../client-order-working.md).
