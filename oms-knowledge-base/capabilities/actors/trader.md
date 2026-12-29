---
type: Actor
title: "Trader"
description: "A person on the trading desk who enters client orders, works them in the market and watches their fills."
tags: [actor, human, trading-desk]
status: stable
updated: "2026-12-28T23:02:16Z"
kind: "human"
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/security/OmsRole.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/CommandAuthorizationIntegrationTest.java"
---
# Trader

A person on the trading desk who enters client orders, works them in the market and watches their fills.

## Responsibilities of the Trader

- Enters orders and asks to cancel or replace them.
- Places market orders from a client order.
- Watches orders and fills on the live blotter.
- Searches orders and their history.

## Role of the Trader

Holds `oms-client` and `oms-trader`: create, cancel request, replace request and `OrderPlaceCmd`. Commands of the
venue and of operations answer `403`. In the UI the trader sees Orders, Executions and Order Entry; to cancel,
replace or place, an API client is needed. Identity of the local stack: `trader-1`. See
[Command API](../../domain/interfaces/command-api.md#roles-per-command-type).
