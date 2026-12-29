---
type: Requirement
title: "Keep notices on an order"
description: "An order keeps a list of notices that say why it was rejected or expired, or why a cancel or replace was refused."
tags: [functional, notices, reject-reason, messages]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-079"
priority: "should"
implementation: "implemented"
capability: "/capabilities/order-query.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/notice/OrderNotices.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/notice/OrderNoticesTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ExchangeWorkflowIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/EndOfDayIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ClientReplaceIntegrationTest.java"
---
# Keep notices on an order

An order keeps a list of notices that say why it was rejected or expired, or why a cancel or replace was refused.

- **Given** a venue reject, a refused cancel or replace, or an expiry,
- **when** it is applied to the order,
- **then** a notice with its type, severity, text and time is appended to the order.

The 50 latest notices are kept, each at most 255 characters. Notices are never cleared, unlike the latest reject reason.

Capability: [order-query](../order-query.md).
