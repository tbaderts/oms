---
aliases: [architecture/event-sourcing]
type: Decision
id: "ADR-002"
title: "Decision: Event Sourcing with Snapshots"
description: "The current order stays in a table, and every change is also appended as an event with a full snapshot of the order, in the same transaction."
tags: [decision, event-sourcing]
status: stable
updated: "2026-12-28T22:50:28Z"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OrderEventAppender.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OrderReplayService.java"
  - resource: "repo:specs/policies/architecture-policies.md"
---
# Decision: Event Sourcing with Snapshots

## Context
The OMS needs an audit trail of every order change and the ability to reconstruct past states.

## Decision
Keep the current order in `orders` and append each change to `order_events` (per-order version,
command, resulting state, full snapshot) in the same transaction, through one appender.

## Consequences
- Replay is a lookup, not a fold; events are larger than deltas.
- The `orders` table stays the truth. How the log works is in
  [Event Sourcing](../concepts/event-sourcing.md) and [Event Log](../../framework/event-log.md).
- The event's snapshot is the only stored copy of the order as of that change: the outbox's
  `ORDER` and `EXECUTION` rows point at it instead of copying it.
- Ids of `orders`, `executions`, `order_events` and the projection table are drawn in blocks
  of 50 (pooled-lo). With several instances, id order is therefore not commit order
  across instances. Order by `(order_id, version)` where order matters; replay does
  ([Testing Patterns](../../delivery/testing.md)).
- A path that changes an order without appending is a defect (policy P-05), detectable by replay.

Capability: [Event Sourcing and Replay](../../capabilities/event-sourcing-and-replay.md).

Context: [C4 Model](../context/c4-model.md).
