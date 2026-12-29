---
type: Requirement
title: "The replica is fresh"
description: "The query service reports itself down when its replica is further behind the primary than the limit."
tags: [non-functional, availability, replication, health]
status: stable
updated: "2026-12-28T22:47:40Z"
id: "NFR-021"
priority: "should"
implementation: "implemented"
capability: "/capabilities/retention-and-archive.md"
category: "availability"
metric: "Replication lag at which the query service reports down"
target: "30 s (configured default)"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T22:47:40Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/health/ReplicationHealthIndicator.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/health/ReplicationLagMetrics.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/archive/ReplicationHeartbeat.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/health/ReplicationHealthIndicatorTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/QueryServiceReplicaIntegrationTest.java"
---
# NFR-021 The replica is fresh

The query service reports itself down when its replica is further behind the primary than the limit.

| Category | Metric | Target |
|---|---|---|
| availability | Replication lag at which the query service reports down | 30 s (configured default) |

## How it is met

- The primary writes a heartbeat every second. `ReplicationHealthIndicator` takes the age of the newest one on the replica
  as the lag. The limit is `oms.query.max-replication-lag`.
- **Exception:** when the heartbeat is old, but the subscription runs, has applied all it received and heard from the
  primary in the last 2 minutes, the service stays up with the reason `primary-idle`. Then only the primary's oms-core
  is down, and no data is missing.
- `ReplicationLagMetrics` exports the lag as `oms.query.replication.lag`; the alert `oms-replication-lag` watches it.

## How it is verified

- `ReplicationHealthIndicatorTest`: the 30 s limit, a stopped subscription, the idle and the silent primary.
- `QueryServiceReplicaIntegrationTest`: health goes down when replication stops, and up again afterwards.

## Known gaps

- The lag compares the clocks of two hosts, so a clock difference adds to it.

Capability: [History Retention and Archive](../retention-and-archive.md).
