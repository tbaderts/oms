---
type: Actor
title: "Venue"
description: "The market an order is sent to. Today the exchange simulator plays it; later a market adapter will connect real venues."
tags: [actor, external, exchange, market]
status: stable
updated: "2026-12-28T23:02:16Z"
kind: "external"
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/security/OmsRole.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/CommandAuthorizationIntegrationTest.java"
  - resource: "repo:oms-exchange-simulator/src/main/java/org/omslab/simulator/engine/ExchangeEngine.java"
---
# Venue

The market an order is sent to. Today the exchange simulator plays it; later a market adapter will connect real venues.

## Responsibilities of the Venue

- Acknowledges or rejects orders.
- Reports fills, busts and corrections.
- Confirms or refuses cancels and replaces.

## Role of the Venue

Over REST its answers need `oms-venue`: `OrderAcceptCmd`, `OrderRejectCmd`, `ExecutionCreateCmd`,
`OrderCancelCmd`, `OrderCancelRejectCmd` and `OrderReplaceCmd`. Busts and corrections need `oms-ops`. The
exchange simulator answers over the Kafka topic `commands`, which is not role-checked (TD-15). Identity of the
local stack: `oms-venue-dev`. See [Command API](../../domain/interfaces/command-api.md#roles-per-command-type).
