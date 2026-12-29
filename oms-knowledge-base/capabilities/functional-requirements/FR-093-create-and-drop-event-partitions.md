---
type: Requirement
title: "Create and drop event partitions"
description: "Monthly partitions of the event log exist ahead of time, and past ones are dropped only when they are empty and older than the retention period."
tags: [functional, partitions, housekeeping, database]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-093"
priority: "must"
implementation: "implemented"
capability: "/capabilities/retention-and-archive.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/archive/PartitionMaintenance.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/PartitionMaintenanceIntegrationTest.java"
---
# Create and drop event partitions

Monthly partitions of the event log exist ahead of time, and past ones are dropped only when they are empty and older than the retention period.

- **Given** the monthly partitions of `order_events`,
- **when** partition maintenance runs,
- **then** the current month and the next two exist, and a past partition is dropped only when it is empty and beyond the retention period.

It runs on the primary only; the replica gets no new monthly partitions.

Capability: [retention-and-archive](../retention-and-archive.md).
