---
type: Requirement
title: "Set the expire time from the venue's trading calendar"
description: "A DAY order expires at the end of its venue's next session, with holidays and early closes respected."
tags: [functional, expiry, trading-calendar, holidays, day-order]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-075"
priority: "must"
implementation: "implemented"
capability: "/capabilities/order-expiry-and-close.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/endofday/ExpireTimePolicy.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/calendar/TradingCalendar.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/TradingCalendarIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderExpireTimeIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/PerVenueEndOfDayIntegrationTest.java"
---
# Set the expire time from the venue's trading calendar

A DAY order expires at the end of its venue's next session, with holidays and early closes respected.

- **Given** a new DAY order,
- **when** it is captured,
- **then** its `expireTime` is the end of the first session of its venue at or after receipt, skipping weekends and holidays and using the early time on an early-close day.

A GOOD_TILL_DATE order keeps the client's `expireTime`. An order that names no venue, or one without a calendar, follows the default venue.

Capability: [order-expiry-and-close](../order-expiry-and-close.md).
