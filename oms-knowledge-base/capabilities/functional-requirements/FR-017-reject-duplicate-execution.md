---
aliases: [functional-requirements/FR-017-reject-duplicate-execution]
type: Requirement
title: "Reject duplicate executions"
description: "A fill whose execId the order already has is refused and changes nothing."
tags: [functional, execution-processing, duplicate-fill, idempotence]
status: stable
updated: "2027-01-02T08:08:37Z"
id: "FR-017"
priority: "must"
implementation: "implemented"
capability: "/capabilities/execution-processing.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/execution/tasks/PersistExecutionTask.java"
  - resource: "repo:oms-core/src/main/resources/db/changelog/003-event-sourcing-and-outbox.yaml"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/EventSourcingIntegrationTest.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/execution/tasks/DeduplicateExecutionTask.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/execution/tasks/DeduplicateExecutionTaskTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ConflictingRepeatIntegrationTest.java"
---
# Reject duplicate executions

The `execId` identifies a fill on its order. A fill that repeats a stored `execId` is refused as
`Execution already applied`, whatever the order's state is by now, and the unique constraint
`uq_executions_order_id_execid` guards it under concurrency.

- **REST** answers `409` with `urn:oms:error:duplicate-command`; **Kafka** acknowledges the record.
- **Another quantity or price under a stored `execId`** is not the same fill. It is refused too, but **REST**
  answers `409` with `urn:oms:error:conflicting-repeat`, and over **Kafka** it is
  [kept for an operator](FR-068-keep-refused-venue-facts-for-an-operator.md).

Capability: [execution-processing](../execution-processing.md).
