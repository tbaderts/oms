---
type: Requirement
title: "Reconcile orders with their event log"
description: "A scheduled job checks that every order that got an event is at its latest version with no gap in its log, compares a sample of orders with their latest snapshot, and reports any order whose state the log does not explain."
tags: [functional]
status: draft
updated: "2026-12-25T15:04:00Z"
id: "FR-052"
priority: "should"
implementation: "implemented"
capability: "/capabilities/event-sourcing-and-replay.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-11-14T12:00:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/reconciliation/EventLogReconciler.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/EventLogReconcilerIntegrationTest.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/reconciliation/EventLogCoverageCheck.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/EventLogCoverageIntegrationTest.java"
---
# FR-052 Reconcile orders with their event log

A scheduled job checks that every order that got an event is at its latest version with no gap in its log, compares a sample of orders with their latest snapshot, and reports any order whose state the log does not explain.

`EventLogReconciler` detects a change made without an event (a breach of policy P-05) in production rather than only in tests (SPEC-0049). It also compares each sampled order's running
`notional` with the sum over its applied executions (SPEC-0143). `EventLogCoverageCheck` checks the versions
of every order that got an event since the last run, not only of the sample, and an alert fires on any
finding (SPEC-0147).

Capability: [event-sourcing-and-replay](../event-sourcing-and-replay.md).
