---
type: Capability
title: "History Retention and Archive"
description: "Moving old closed orders out of the primary database after the retention period, while they stay readable on an archive replica."
tags: [retention, archive, old-orders, record-keeping, partitions, replica, housekeeping]
status: stable
updated: "2026-12-28T23:02:15Z"
maturity: "implemented"
commands: []
features: ["job:PartitionMaintenance", "job:RetentionJob", "job:ReplicationHeartbeat"]
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:15Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/archive/RetentionJob.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/archive/ReplicaVerifier.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/archive/PartitionMaintenance.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/archive/ReplicationHeartbeat.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/config/QueryProfileGuard.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/RetentionJobIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/PartitionMaintenanceIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/QueryServiceReplicaIntegrationTest.java"
relations:
  dependsOn: [/capabilities/order-expiry-and-close.md]
---
# History Retention and Archive

The primary database keeps recent orders only. An archive replica gets every change and keeps the old orders.

## When an order is archived

An order leaves the primary when it has been CLOSED for longer than the retention period, 30 days by default,
and the replica is verified to hold the same rows. Every 10 minutes the retention job takes up to 200 such
orders. An order that cannot be verified stays on the primary and is tried again.

## How archived orders are read

The query service, oms-core with the profile `query`, serves the query API from the replica. It is read-only,
knows the archived orders too, and reports how far the replica is behind. The primary writes a heartbeat every
second for that.

## How the event log stays small

The event log has one partition for each month. An hourly job creates the partitions of the next two months
and drops old ones when they are empty.

## Actors and use cases of history retention and archive

- [UC-027 Archive closed orders and read them later](use-cases/UC-027-archive-closed-orders-and-read-them-later.md): [Operations User](actors/operations-user.md), [Scheduler](actors/scheduler.md)

## Requirements of history retention and archive

- [FR-091 Archive closed orders after the retention period](functional-requirements/FR-091-archive-closed-orders-after-the-retention-period.md)
- [FR-092 Read archived orders](functional-requirements/FR-092-read-archived-orders.md)
- [FR-093 Create and drop event partitions](functional-requirements/FR-093-create-and-drop-event-partitions.md)
- [NFR-020 History is never lost by archiving](non-functional-requirements/NFR-020-history-is-never-lost-by-archiving.md)
- [NFR-021 The replica is fresh](non-functional-requirements/NFR-021-the-replica-is-fresh.md)
- [NFR-029 Backup and disaster recovery](non-functional-requirements/NFR-029-backup-and-disaster-recovery.md)

## Interfaces and details of history retention and archive

- [Retention and Archive](../architecture/concepts/retention-and-archive.md): replication, verification and recovery
- [State Store: read-only query service](../architecture/concepts/state-store.md#read-only-query-service)
- [Event Log: partitions](../framework/event-log.md#partitions)

## Known gaps of history retention and archive

- **No backup and no disaster recovery** ([NFR-029](non-functional-requirements/NFR-029-backup-and-disaster-recovery.md)).
- The replica gets no new monthly partitions (TD-32).
- Some command-log rows are never deleted (TD-24).
- A `clOrdId` of an archived order can be used again, because the primary no longer knows it.
