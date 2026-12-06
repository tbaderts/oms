---
type: Actor
title: "Trader"
description: "A person on the trading desk who enters, watches and manages client orders."
tags: [actor, human]
status: draft
updated: "2026-12-06T14:00:00Z"
kind: "human"
---
# Trader

A person on the trading desk who enters, watches and manages client orders.

## Responsibilities

- Enters and cancels client orders (REST command API or the admin UI).
- Watches orders and fills on the live blotter.
- Searches orders and their history.

## Role

Holds `oms-client` and `oms-trader` (SPEC-0098): it may create orders, request cancels and
replaces, and place market orders for a client order (`OrderPlaceCmd`). Venue and operations
commands answer `403`. Dev user: `trader-1`. See [Command API](../../domain/interfaces/command-api.md#roles-per-command-type).
