---
aliases: [functional-requirements/FR-017-reject-duplicate-execution]
type: Requirement
title: "Reject duplicate executions"
description: "An execution with an execID already applied to the order is refused and changes nothing."
tags: [functional, execution-processing]
status: draft
updated: "2026-12-25T10:00:00Z"
id: "FR-017"
priority: "must"
implementation: "implemented"
capability: "/capabilities/execution-processing.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/execution/tasks/PersistExecutionTask.java"
  - resource: "repo:oms-core/src/main/resources/db/changelog/003-event-sourcing-and-outbox.yaml"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/EventSourcingIntegrationTest.java"
---
# Reject duplicate executions

`DeduplicateExecutionTask`, the second step of the fill pipeline, checks `existsByOrderIdAndExecId` and refuses the fill as `Execution already applied`, whatever the order's state is by now (SPEC-0135); the unique constraint `uq_executions_order_id_execid` backs it under concurrency. Over Kafka the repeat is acknowledged, not dead-lettered; REST answers `409 urn:oms:error:duplicate-command` (SPEC-0145; `400` before). The check compares the `execId` only: a fill that reuses a stored `execId` with another quantity or price is treated as the same fill.

Capability: [execution-processing](../execution-processing.md).
