---
type: Use Case
title: "Archive closed orders and read them later"
description: "Old closed orders leave the primary database by themselves and stay readable on the archive replica."
tags: [use-case, archive, retention, old-orders]
status: stable
updated: "2026-12-28T23:02:13Z"
id: "UC-027"
actors: [/capabilities/actors/scheduler.md, /capabilities/actors/operations-user.md]
capability: "/capabilities/retention-and-archive.md"
---
# UC-027 Archive closed orders and read them later

Old closed orders leave the primary database by themselves and stay readable on the archive replica.

Capability: [retention-and-archive](../retention-and-archive.md). Actors: [Scheduler](../actors/scheduler.md), [Operations User](../actors/operations-user.md).

## Preconditions

- The archive replica runs and is up to date.
- The order has been CLOSED for longer than the retention period (30 days by default).

## Main Flow

1. The retention job compares the rows of the order on the primary and on the replica.
2. If they are the same, it deletes the rows on the primary.
3. An operations user reads the order later through the query service on the replica.

## Alternative Flows

- The replica is behind, different or not reachable: nothing is deleted, and the order is tried again later.
- No replica is configured: nothing is archived.

## Postconditions

- The primary holds recent orders only, and no history is lost.

## Requirements

- [FR-091 Archive closed orders after the retention period](../functional-requirements/FR-091-archive-closed-orders-after-the-retention-period.md)
- [FR-092 Read archived orders](../functional-requirements/FR-092-read-archived-orders.md)
- [FR-093 Create and drop event partitions](../functional-requirements/FR-093-create-and-drop-event-partitions.md)
- [NFR-020 History is never lost by archiving](../non-functional-requirements/NFR-020-history-is-never-lost-by-archiving.md)
- [NFR-021 The replica is fresh](../non-functional-requirements/NFR-021-the-replica-is-fresh.md)
- [NFR-029 Backup and disaster recovery](../non-functional-requirements/NFR-029-backup-and-disaster-recovery.md)
