---
type: Requirement
title: "Read the event log of an order"
description: "Clients can read every event of one order, oldest first, with its version, command, resulting state, metadata and changes, optionally for one execution."
tags: [functional, order-query, history, audit-trail]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-053"
priority: "should"
implementation: "implemented"
capability: "/capabilities/order-query.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-11-14T12:00:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/api/OrderQueryController.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderEventQueryIntegrationTest.java"
---
# FR-053 Read the event log of an order

Clients can read every event of one order, oldest first, with its version, command, resulting state, metadata and changes, optionally for one execution.

`GET /api/query/orders/{orderId}/events` (`getOrderEvents`), filterable by `execId` ([Query API](../../domain/interfaces/query-api.md)).

Capability: [order-query](../order-query.md).
