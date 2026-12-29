---
type: Use Case
title: "Expire and close orders at end of day"
description: "Orders whose time in force ran out expire, and at the end of the trading day of a venue its finished orders are closed."
tags: [use-case, end-of-day, expiry, housekeeping]
status: stable
updated: "2026-12-28T23:02:13Z"
id: "UC-014"
actors: [/capabilities/actors/scheduler.md, /capabilities/actors/operations-user.md]
capability: "/capabilities/order-expiry-and-close.md"
---
# UC-014 Expire and close orders at end of day

Orders whose time in force ran out expire, and at the end of the trading day of a venue its finished orders are closed.

Capability: [order-expiry-and-close](../order-expiry-and-close.md). Actors: [Scheduler](../actors/scheduler.md), [Operations User](../actors/operations-user.md).

## Preconditions

- One instance leads the scheduled jobs.

## Main Flow

1. When an order is created, the OMS sets its expire time from its time in force and the calendar of its venue.
2. Every minute, each working order whose expire time has passed is expired (`OrderExpireCmd`) and becomes EXP.
3. At the end of day of a venue, the rest of its due orders expire, and its finished orders (FILLED, CXL, REJ, EXP) are closed (`OrderCloseCmd`).

## Alternative Flows

- An operations user expires or closes one order by sending the command.
- The venue does not trade on that day: its end of day is skipped.
- An order changes at the same moment: it is skipped, and the next run takes it.

## Postconditions

- Only working orders of later sessions stay open.

## Requirements

- [FR-055 Expire orders when their time in force runs out](../functional-requirements/FR-055-expire-orders.md)
- [FR-056 Close finished orders at end of day](../functional-requirements/FR-056-close-finished-orders.md)
- [FR-075 Set the expire time from the venue's trading calendar](../functional-requirements/FR-075-set-the-expire-time-from-the-venues-trading-calendar.md)
