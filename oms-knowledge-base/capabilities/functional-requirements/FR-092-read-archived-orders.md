---
type: Requirement
title: "Read archived orders"
description: "An order that was archived can still be read through the query service on the replica."
tags: [functional, archive, old-orders, query-service]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-092"
priority: "must"
implementation: "implemented"
capability: "/capabilities/retention-and-archive.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/archive/ReplicaSchema.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/config/QueryProfileGuard.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/QueryServiceReplicaIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/QueryProfileIntegrationTest.java"
---
# Read archived orders

An order that was archived can still be read through the query service on the replica.

- **Given** an archived order,
- **when** a reader asks the query service for it,
- **then** it is still returned.

The query service is oms-core in the read-only profile `query`, on the archive replica.

Capability: [retention-and-archive](../retention-and-archive.md).
