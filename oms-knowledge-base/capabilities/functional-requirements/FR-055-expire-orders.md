---
type: Requirement
title: "Expire orders when their time in force runs out"
description: "A working order whose time in force has run out (DAY at end of day, GTD at its expire time, or an explicit expire command) moves to EXP and its open quantity is closed."
tags: [functional, order-expiry, time-in-force, day-order, good-till-date]
status: stable
updated: "2026-12-28T23:10:45Z"
id: "FR-055"
priority: "must"
implementation: "implemented"
capability: "/capabilities/order-expiry-and-close.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-11-14T12:00:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/endofday/OrderExpiryService.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderExpiryCloseIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/EndOfDayIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderExpireTimeIntegrationTest.java"
---
# FR-055 Expire orders when their time in force runs out

Every order has an `expireTime`. A poll every minute expires each working order whose time has passed, and
the end of day of a venue expires those of its orders that are due by then. The order becomes EXP, its
`leavesQty` is 0 and its fills stay.

Expiry goes through `OrderExpireCmd`, sent by the scheduler or an operator, so it is logged and
published like any other change. How the time is set is
[FR-075](FR-075-set-the-expire-time-from-the-venues-trading-calendar.md).

Capability: [order-expiry-and-close](../order-expiry-and-close.md).
