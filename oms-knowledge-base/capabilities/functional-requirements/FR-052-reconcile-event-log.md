---
type: Requirement
title: "Reconcile orders with their event log"
description: "A scheduled job checks that every order that got an event is at its latest version with no gap in its log, compares a sample of orders with their latest snapshot, and reports any order whose state the log does not explain."
tags: [functional, audit, reconciliation, event-log, consistency]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-052"
priority: "should"
implementation: "implemented"
capability: "/capabilities/event-sourcing-and-replay.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-11-14T12:00:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/reconciliation/EventLogReconciler.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/EventLogReconcilerIntegrationTest.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/reconciliation/EventLogCoverageCheck.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/EventLogCoverageIntegrationTest.java"
---
# FR-052 Reconcile orders with their event log

Every 5 minutes, on one instance, a job looks for orders whose state their event log does not explain:

- **versions:** every order that got an event since the last run is at the highest version of its log,
  and the versions have no gap;
- **content:** a sample of orders equals the snapshot of their latest event, and their running
  `notional` equals the sum over their applied executions.

An alert fires on any finding. The job never repairs. How it works is in
[Event Log](../../framework/event-log.md#checking-the-log-against-the-orders).

Capability: [event-sourcing-and-replay](../event-sourcing-and-replay.md).
