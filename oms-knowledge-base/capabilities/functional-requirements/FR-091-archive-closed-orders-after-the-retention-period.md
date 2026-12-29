---
type: Requirement
title: "Archive closed orders after the retention period"
description: "An order closed for longer than the retention period leaves the primary database, but only once the archive replica holds the same rows."
tags: [functional, archive, retention, delete, housekeeping]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-091"
priority: "must"
implementation: "implemented"
capability: "/capabilities/retention-and-archive.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/archive/RetentionJob.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/archive/ReplicaVerifier.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/RetentionJobIntegrationTest.java"
---
# Archive closed orders after the retention period

An order closed for longer than the retention period leaves the primary database, but only once the archive replica holds the same rows.

- **Given** an order closed for longer than the retention period,
- **when** the retention job runs,
- **then** its rows are deleted from the primary, but only when the replica holds the same rows.

The retention period is 30 days by default. An order that cannot be verified keeps every row and is tried again.

Capability: [retention-and-archive](../retention-and-archive.md).
