---
aliases: [functional-requirements/FR-020-append-event-per-change]
type: Requirement
title: "Record every order change as a versioned event"
description: "Every state change of an order appends exactly one event with the next contiguous per-order version, in the same transaction."
tags: [functional, event-sourcing, event-log, audit, version]
status: stable
updated: "2026-12-28T23:30:32Z"
id: "FR-020"
priority: "must"
implementation: "implemented"
capability: "/capabilities/event-sourcing-and-replay.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OrderEventAppender.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/model/OrderEvent.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/EventSourcingIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderTreeRippleIntegrationTest.java"
---
# Record every order change as a versioned event

Versions start at 1 and have no gap, and `(order_id, version)` is unique. Every change writes an event:

- **create and venue answers:** `NEW_ORDER`, `ACK`, `REJ`, `CXL`, `CXL_REJ`, `REPLACE`, `REPLACE_REJ`;
- **client requests:** `CXL_REQUEST`, `REPLACE_REQUEST`, `PLACE`;
- **executions:** `PARTIAL_FILL`, `FILL`, `EXEC_BUST`, `EXEC_WHACK`, `EXEC_CORRECT`;
- **end of life:** `EXP`, `CLOSE`;
- **a client order whose market order changed:** `PARTIAL_FILL` or `FILL` for a fill, else the events that start
  with `CHILD_`. When that change answers the client order's pending cancel or replace, `CXL`,
  `CXL_REJ`, `REPLACE` or `REPLACE_REJ` follows. If the market order's close answers it, that is the only event.

The columns are in [Order Event](../../domain/model/order-event.md).

Capability: [event-sourcing-and-replay](../event-sourcing-and-replay.md).
