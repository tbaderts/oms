---
type: Capability
title: "Order Expiry and Close"
description: "Orders expire when their time in force runs out, by the trading calendar of their venue with its holidays, and finished orders are closed at end of day."
tags: [expiry, close, end-of-day, time-in-force, day-order, good-till-date, trading-calendar, holidays]
status: stable
updated: "2026-12-28T23:09:41Z"
maturity: "implemented"
commands: ["OrderExpireCmd", "OrderCloseCmd"]
features: ["openapi:/execute", "job:EndOfDayScheduler"]
generated: { by: claude-code/claude-opus-5-5, at: "2026-11-02T12:00:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/endofday/EndOfDayScheduler.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/endofday/OrderExpiryService.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/endofday/EndOfDayService.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/endofday/ExpireTimePolicy.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/calendar/TradingCalendar.java"
  - resource: "repo:oms-core/src/main/resources/trading-calendar.yml"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/EndOfDayIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/TradingCalendarIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/PerVenueEndOfDayIntegrationTest.java"
---
# Order Expiry and Close

An order whose time in force runs out becomes EXP. An order that is finished becomes CLOSED, and its
state never changes again; a bust or correction still adjusts its quantities. CLOSED also starts the time after which the order is
[archived](retention-and-archive.md).

## When an order expires

The OMS sets `expireTime` when it creates the order.

| Time in force | `expireTime` |
|---|---|
| GOOD_TILL_DATE | the time the client gave. It is required and must be in the future |
| GOOD_TILL_CANCEL | not supported: the order is refused |
| DAY, none, and all others | the end of the first session of the order's venue at or after receipt. Weekends and holidays are skipped, and an early close is respected |

- **The venue** is `exDestination`, else `securityExchange`, else the default venue. A venue without a calendar
  uses the default one.
- **A placed market order** never expires later than its client order.

## What the scheduled jobs do at expiry and end of day

Both run on one instance, the leader, with one transaction for each order.

- **Every minute:** each LIVE or UNACK order whose `expireTime` has passed is expired.
- **At the end of day of each venue:** the due orders of that venue expire, and its finished orders (FILLED,
  CXL, REJ, EXP) are closed. On a holiday nothing happens.

`EXP` closes the open quantity and keeps the fills. A notice on the order says why it expired. An order that
is held behind a dead letter is left for a later run. An operator can also expire or close one order by
sending the command.

## Settings of the trading calendar

The calendar is `trading-calendar.yml` (`oms.trading-calendar.*`): per venue the time zone, end-of-day time,
non-trading days, holidays and early closes. The shipped one has XNAS for 2026 and 2027. An invalid calendar
stops oms-core at start-up. `oms.end-of-day.enabled=false` turns both jobs off.

## Actors and use cases of order expiry and close

- [UC-014 Expire and close orders at end of day](use-cases/UC-014-end-of-day.md): [Operations User](actors/operations-user.md), [Scheduler](actors/scheduler.md)

## Requirements of order expiry and close

- [FR-055 Expire orders when their time in force runs out](functional-requirements/FR-055-expire-orders.md)
- [FR-075 Set the expire time from the venue's trading calendar](functional-requirements/FR-075-set-the-expire-time-from-the-venues-trading-calendar.md)
- [FR-056 Close finished orders at end of day](functional-requirements/FR-056-close-finished-orders.md)
- [NFR-001 Idempotent command handling](non-functional-requirements/NFR-001-idempotent-command-handling.md)
- [NFR-002 Concurrency on orders](non-functional-requirements/NFR-002-optimistic-concurrency.md)

## Interfaces and details of order expiry and close

- [Command API](../domain/interfaces/command-api.md)
- [Message API](../domain/interfaces/message-api.md)
- [Order Lifecycle](../domain/concepts/order-lifecycle.md): states and transitions
- [Order](../domain/model/order.md): `expireTime` and notices
- [Runbook for end-of-day failures](../infrastructure/observability.md#oms-end-of-day-failures)

## Known gaps of order expiry and close

- **The OMS does not cancel at the venue before it expires an order** (TD-28). A fill that crosses the expiry is refused.
- The calendar is kept by hand. A change does not move the `expireTime` of stored orders.
- IMMEDIATE_OR_CANCEL, FILL_OR_KILL and the auction times in force expire at end of day. The venue is expected to end them earlier.
