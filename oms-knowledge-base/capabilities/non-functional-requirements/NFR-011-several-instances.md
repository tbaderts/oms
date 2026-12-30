---
type: Requirement
title: "Run several oms-core instances safely"
description: "oms-core can run as several instances against one database without losing ordering, duplicating scheduled work or applying a command twice."
tags: [non-functional, scalability, reliability, leadership]
status: stable
updated: "2026-12-30T12:53:54Z"
id: "NFR-011"
priority: "should"
implementation: "implemented"
capability: "/capabilities/event-publication.md"
category: "scalability"
metric: "Ordering violations, duplicate scheduled runs and double-applied commands with two instances"
target: "0; the relay is taken over within 10 s of a clean stop"
generated: { by: claude-code/claude-opus-5-5, at: "2026-11-14T12:00:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/leadership/Leadership.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OutboxRelay.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/tree/TreeLock.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/TwoInstanceIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderVersionTwoInstanceIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ClientReplaceTwoInstanceIntegrationTest.java"
---
# NFR-011 Run several oms-core instances safely

oms-core can run as several instances against one database without losing ordering, duplicating scheduled work or applying a command twice.

| Category | Metric | Target |
|---|---|---|
| scalability | Ordering violations, duplicate scheduled runs and double-applied commands with two instances | 0; the relay is taken over within 10 s of a clean stop |

## How it is met

- The outbox relay and the scheduled jobs each run on one leader per database. `Leadership` holds a PostgreSQL advisory
  lock per role. A free scheduler role is taken at the next run of a job, at most about 60 s later.
  The replication heartbeat has no leader: every instance writes it, which does no harm.
- Commands on one order tree wait for the same row lock, on whichever instance they arrive.
- The hold behind a dead-lettered command is in the database, so every instance respects it.

Mechanism: [Transactions and Locking](../../architecture/patterns/transaction-handling.md).

## How it is verified

- `TwoInstanceIntegrationTest`: one relay leader and its takeover, end of day and reconciliation on the leader only,
  commands under contention, a hold seen by both instances.
- `OrderVersionTwoInstanceIntegrationTest`: every version and concurrency scenario with a second instance running.
- `ClientReplaceTwoInstanceIntegrationTest`: a client order's replace, requested on one instance and answered on the
  other.
- `EventOrderArchitectureTest`: no repository query compares or orders by the id of an order event.

## Known gaps

- No load run with two instances has been recorded ([NFR-017](NFR-017-sustained-throughput.md)).

Capability: [Event Publication](../event-publication.md).
