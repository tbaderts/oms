---
type: Requirement
title: "Republish events from the event log"
description: "A downstream system that lost data can be sent the events of an order or a trade date again."
tags: [functional, replay, resend, booking, recovery]
status: draft
updated: "2026-12-28T23:02:11Z"
id: "FR-102"
priority: "could"
implementation: "not-implemented"
capability: "/capabilities/booking-integration.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OrderEventAppender.java"
---
# Republish events from the event log

A downstream system that lost data can be sent the events of an order or a trade date again.

- **Given** a consumer that lost data Kafka no longer keeps,
- **when** an operator asks for a republish of one order or one trade date,
- **then** the messages are sent again from the event log, and the consumer can recognise them as repeats.

Not built (TD-23). Today a consumer can only read again what Kafka still keeps.

Capability: [booking-integration](../booking-integration.md).
