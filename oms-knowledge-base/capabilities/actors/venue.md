---
type: Actor
title: "Venue"
description: "The market an order is sent to; today the exchange simulator plays it, later a market adapter will connect real venues."
tags: [actor, external]
status: draft
updated: "2026-12-06T14:00:00Z"
kind: "external"
---
# Venue

The market an order is sent to; today the exchange simulator plays it, later a market adapter will connect real venues.

## Responsibilities

- Acknowledges or rejects orders.
- Reports fills.
- Confirms or rejects cancels.

## Role

Over REST the venue's answers need `oms-venue` (SPEC-0098): `OrderAcceptCmd`, `OrderRejectCmd`,
`ExecutionCreateCmd`, `OrderCancelCmd`, `OrderCancelRejectCmd` and `OrderReplaceCmd`. The exchange
simulator answers over the Kafka `commands` topic, which is not role-checked, so it needs no role. A
person or tool acting for the venue over REST uses the dev client `oms-venue-dev`. See
[Command API](../../domain/interfaces/command-api.md#roles-per-command-type).
