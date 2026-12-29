---
type: Requirement
title: "Close finished orders at end of day"
description: "At end of day every order that can do nothing more (filled, cancelled, rejected, expired) is closed, so only working orders remain open."
tags: [functional, order-close, end-of-day, housekeeping]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-056"
priority: "must"
implementation: "implemented"
capability: "/capabilities/order-expiry-and-close.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-11-14T12:00:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/endofday/EndOfDayService.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/EndOfDayIntegrationTest.java"
---
# FR-056 Close finished orders at end of day

At end of day every order that can do nothing more (filled, cancelled, rejected, expired) is closed, so only working orders remain open.

The end-of-day job sends `OrderCloseCmd` through the command dispatcher on one leader instance.

Capability: [order-expiry-and-close](../order-expiry-and-close.md).
