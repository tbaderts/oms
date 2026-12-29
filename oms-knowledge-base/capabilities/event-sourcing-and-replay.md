---
type: Capability
title: "Event Sourcing and Replay"
description: "The audit trail of an order: every change recorded as an event with who, when and what, from which the order can be rebuilt at any version."
tags: [audit, audit-trail, event-sourcing, history, replay, who-changed-what]
status: stable
updated: "2026-12-28T23:16:14Z"
maturity: "implemented"
commands: []
features: ["job:EventLogReconciler"]
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OrderEventAppender.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OrderReplayService.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/commandlog/CommandLogWriter.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/reconciliation/EventLogReconciler.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/EventSourcingIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/EventMetadataIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/CommandLogIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/EventLogReconcilerIntegrationTest.java"
---
# Event Sourcing and Replay

Every change of an order is recorded as an event that is never changed. The log says what happened, when, who
caused it and by which command, and it can rebuild the order.

## What the audit trail answers

- **What changed?** Each event has the version of the order and a snapshot of the whole order after it.
- **Who caused it?** Each event names the sender, the source and the command.
- **What was tried but not applied?** The command log has the commands with their outcome, also the refused
  and the forbidden ones.
- **What did the order look like at a point in time?** Replay up to a version gives the order as it was.

## How the log is kept true

- An event is written in the same transaction as the change. If one fails, neither remains.
- Versions of an order have no gap, and two commands cannot write the same one.
- A job regularly checks the versions of changed orders, compares a sample of orders with their events, and
  raises an alert if they differ. It never repairs.
- Events written by older versions of the software are still readable.

## Actors and use cases of event sourcing and replay

- [UC-008 Audit and replay an order's history](use-cases/UC-008-audit-order-history.md): [Operations User](actors/operations-user.md), [Developer](actors/developer.md)

## Requirements of event sourcing and replay

- [FR-020 Record every order change as a versioned event](functional-requirements/FR-020-append-event-per-change.md)
- [FR-021 Reconstruct orders from their events](functional-requirements/FR-021-replay-orders.md)
- [FR-022 Leave no partial writes on failure](functional-requirements/FR-022-atomic-command-processing.md)
- [FR-049 Log every command and its outcome](functional-requirements/FR-049-log-every-command.md)
- [FR-051 Record who, where and what changed on every event](functional-requirements/FR-051-record-event-metadata.md)
- [FR-052 Reconcile orders with their event log](functional-requirements/FR-052-reconcile-event-log.md)
- [NFR-003 Complete audit trail of order changes](non-functional-requirements/NFR-003-auditability.md)
- [NFR-008 Orders can be rebuilt from their events](non-functional-requirements/NFR-008-replayability.md)
- [NFR-023 Old events stay readable](non-functional-requirements/NFR-023-old-events-stay-readable.md)

## Interfaces and details of event sourcing and replay

- [Event Log](../framework/event-log.md): how events are written, partitioned and read
- [Event Sourcing and Aggregates](../architecture/concepts/event-sourcing.md): the principles, replay and reconciliation
- [Order Event](../domain/model/order-event.md): the fields
- [Command Log](../domain/model/command-log.md)
- [Query API](../domain/interfaces/query-api.md)
- [Event Sourcing decision](../architecture/decisions/ADR-002-event-sourcing.md)

## Known gaps of event sourcing and replay

- Replay is code for developers and tests; no endpoint offers it.
- Messages cannot be published again from the log (TD-23).
- Some command-log rows are never deleted (TD-24).
