---
aliases: [non-functional-requirements/NFR-003-auditability]
type: Requirement
title: "Complete audit trail of order changes"
description: "Every order state change is recorded in the event log, in the same transaction as the change, with who caused it."
tags: [non-functional, auditability, event-log]
status: stable
updated: "2026-12-28T23:25:34Z"
id: "NFR-003"
priority: "must"
implementation: "implemented"
capability: "/capabilities/event-sourcing-and-replay.md"
category: "auditability"
metric: "Order state changes without a corresponding event"
target: "0"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OrderEventAppender.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/reconciliation/EventLogReconciler.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/EventSourcingIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderVersionIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/EventMetadataIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/EventLogReconcilerIntegrationTest.java"
---
# NFR-003 Complete audit trail of order changes

Every order state change is recorded in the event log, in the same transaction as the change, with who caused it.

| Category | Metric | Target |
|---|---|---|
| auditability | Order state changes without a corresponding event | 0 |

## How it is met

- `OrderEventAppender` writes the event in the command's transaction
  ([FR-020](../functional-requirements/FR-020-append-event-per-change.md)).
- Each event and each `command_log` row names its source and principal: the producer of a Kafka command, the scheduler
  job, or the user in the REST caller's token ([FR-051](../functional-requirements/FR-051-record-event-metadata.md)).
- `EventLogReconciler` compares orders with their events every 5 minutes and reports differences
  ([FR-052](../functional-requirements/FR-052-reconcile-event-log.md)); the alert `oms-event-log-inconsistent` fires on one.

## How it is verified

- `EventSourcingIntegrationTest` compares the events of accept and fills with the expected sequence.
- `OrderVersionIntegrationTest`: after every command, over REST and Kafka, the order's version is that of its latest event.
- `EventMetadataIntegrationTest`: source and principal of Kafka, REST and scheduler commands.
- `EventLogReconcilerIntegrationTest`: a row changed without an event, and a missing version, are found.

## Known gaps

- The principal of a Kafka command is its `producer` header, which nobody verifies
  ([NFR-014](NFR-014-kafka-commands-are-authenticated.md)).
- The reconciler compares the full row only for a sample of orders. Outside the sample it checks only the versions, and
  only of orders that got an event since its last run. A row changed without an event is therefore not found there.

Capability: [Event Sourcing and Replay](../event-sourcing-and-replay.md).
