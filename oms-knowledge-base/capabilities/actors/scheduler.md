---
type: Actor
title: "Scheduler"
description: "The OMS's own background jobs: outbox relay, expiry, end of day, reconciliation, retention and partition maintenance."
tags: [actor, system, jobs, leader]
status: stable
updated: "2026-12-28T23:02:16Z"
kind: "system"
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/endofday/EndOfDayScheduler.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/archive/RetentionJob.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/reconciliation/EventLogReconciler.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/EndOfDayIntegrationTest.java"
---
# Scheduler

The OMS's own background jobs: outbox relay, expiry, end of day, reconciliation, retention and partition maintenance.

## Responsibilities of the Scheduler

- Publishes the messages of the outbox.
- Expires orders whose time in force ran out, and closes finished orders at end of day.
- Compares orders with their event log.
- Archives old closed orders and maintains the partitions of the event log.
- Writes the heartbeat that measures replication lag.

The outbox relay and the scheduled jobs each run on one leading instance. The heartbeat runs on every instance
of the primary. How a leader is chosen is in
[Transactions and Locking](../../architecture/patterns/transaction-handling.md#leader-election-with-advisory-locks).
