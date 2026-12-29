---
aliases: [architecture/shared-table-cqrs]
type: Decision
id: "ADR-003"
title: "Decision: Shared-table CQRS"
description: "Commands and queries have separate APIs and models but use the same tables; a read-only query service runs on a replica of them. No separate read store."
tags: [decision, cqrs]
status: stable
updated: "2026-12-28T22:50:28Z"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/api/QueryController.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/api/CommandController.java"
  - resource: "repo:specs/policies/architecture-policies.md"
---
# Decision: Shared-table CQRS

## Context
CQRS separates writes from reads; a separate read store adds replication and lag.

## Decision
Separate command and query APIs and models (policy P-09), one set of tables. There is no separate read
store: queries go through the [query engine](../../framework/query-engine.md) on the tables the commands
write.

To take load off the primary and to keep serving archived orders, a read-only query service
(`oms-query`) runs the same application in profile `query` on the logical replica of those tables.

## Consequences

- Reads on oms-core are immediately consistent.
- Reads on `oms-query` are behind by the replication lag, which it reports in its health.
- Reads scale with database replicas.

Details: [CQRS](../../framework/cqrs.md), [State Store](../concepts/state-store.md#read-only-query-service).

Capability: [Order Query](../../capabilities/order-query.md).

Context: [C4 Model](../context/c4-model.md).
