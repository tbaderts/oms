---
aliases: [non-functional-requirements/NFR-008-replayability]
type: Requirement
title: "Orders can be rebuilt from their events"
description: "Replaying the event log reproduces every order exactly."
tags: [non-functional, auditability, replay, event-log]
status: stable
updated: "2026-12-28T22:47:40Z"
id: "NFR-008"
priority: "must"
implementation: "implemented"
capability: "/capabilities/event-sourcing-and-replay.md"
category: "auditability"
metric: "Orders whose replay differs from the live row"
target: "0"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OrderReplayService.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/reconciliation/EventLogReconciler.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderVersionIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/EventSourcingIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/replay/ReplayHarnessIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/EventLogReconcilerIntegrationTest.java"
---
# NFR-008 Orders can be rebuilt from their events

Replaying the event log reproduces every order exactly.

| Category | Metric | Target |
|---|---|---|
| auditability | Orders whose replay differs from the live row | 0 |

## How it is met

Each event holds a full snapshot of the order after the change, so `OrderReplayService` reads an order at any version
from one event ([FR-021](../functional-requirements/FR-021-replay-orders.md)). `EventLogReconciler` compares a sample of
live rows with their latest snapshot every 5 minutes and reports differences.

## How it is verified

- `OrderVersionIntegrationTest`: after a full lifecycle, replay gives the stored version, states and quantities.
- `EventSourcingIntegrationTest`: replay at each version.
- `ReplayHarnessIntegrationTest`: the recorded commands, run again in an empty database, give the same snapshots.
- `EventLogReconcilerIntegrationTest`: a row that differs from its snapshot is reported.

## Known gaps

- In production only a sample is compared: the 50 most recent orders and 10 random ones per run (configured).
- An archived order can be replayed only from the replica, because its events have left the primary.

Capability: [Event Sourcing and Replay](../event-sourcing-and-replay.md).
