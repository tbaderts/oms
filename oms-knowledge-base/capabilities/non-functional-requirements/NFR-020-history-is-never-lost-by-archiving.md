---
type: Requirement
title: "History is never lost by archiving"
description: "Archiving deletes a closed order from the primary only after the replica is proven to hold the same rows."
tags: [non-functional, retention, archive, replica]
status: stable
updated: "2026-12-28T22:47:40Z"
id: "NFR-020"
priority: "must"
implementation: "implemented"
capability: "/capabilities/retention-and-archive.md"
category: "retention"
metric: "Rows deleted that the replica lacks; days an order stays on the primary after it closed"
target: "0 rows; at least 30 days (configured default)"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T22:47:40Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/archive/RetentionJob.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/archive/ReplicaVerifier.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/archive/ArchivePreconditions.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/RetentionJobIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ReplicaIntegrationTest.java"
---
# NFR-020 History is never lost by archiving

Archiving deletes a closed order from the primary only after the replica is proven to hold the same rows.

| Category | Metric | Target |
|---|---|---|
| retention | Rows deleted that the replica lacks; days an order stays on the primary after it closed | 0 rows; at least 30 days (configured default) |

## How it is met

- `ReplicaVerifier` compares the order's rows on the primary and the replica, table by table. A difference, or a replica
  that cannot be reached, means that nothing of the order is deleted. A later run tries again.
- `RetentionJob` then locks the order and deletes only if it is still closed at the version that was verified.
- The replica does not apply deletes, so it keeps what the primary drops.
- The period is `oms.retention.closed-order-days` (`OMS_RETENTION_CLOSED_ORDER_DAYS`).

Mechanism: [Retention and Archive](../../architecture/concepts/retention-and-archive.md).

## How it is verified

- `RetentionJobIntegrationTest`: a replica that is behind, different or unreachable blocks the deletion; recent and
  open orders, and orders with pending outbox rows, stay.
- `ReplicaIntegrationTest`: the replica keeps rows that the primary deletes.

## Known gaps

- After archiving, the replica holds the only copy, and nothing backs it up
  ([NFR-029](NFR-029-backup-and-disaster-recovery.md)).
- How long the replica keeps history is not defined.

Capability: [History Retention and Archive](../retention-and-archive.md).
