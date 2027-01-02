---
aliases: [non-functional-requirements/NFR-001-idempotent-command-handling]
type: Requirement
title: "Idempotent command handling"
description: "A command delivered more than once has exactly one effect."
tags: [non-functional, reliability, idempotence]
status: stable
updated: "2027-01-02T08:08:37Z"
id: "NFR-001"
priority: "must"
implementation: "implemented"
capability: "/capabilities/order-capture.md"
category: "reliability"
metric: "Second effects caused by a redelivered command"
target: "0"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/tasks/DeduplicateCommandTask.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/execution/tasks/DeduplicateExecutionTask.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/command/tasks/PersistOrderTask.java"
  - resource: "repo:oms-core/src/main/resources/db/changelog/002-order-idempotency-constraint.yaml"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/DuplicateCommandIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/EventSourcingIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/command/tasks/PersistOrderTaskTest.java"
---
# NFR-001 Idempotent command handling

A command delivered more than once has exactly one effect.

| Category | Metric | Target |
|---|---|---|
| reliability | Second effects caused by a redelivered command | 0 |

## How it is met

Kafka redelivers and clients retry, so every command type has a unique key that is written with its effect:

| Command | Key | Guard | Requirement |
|---|---|---|---|
| Create | `(sessionId, clOrdId)` | `PersistOrderTask` | [FR-004](../functional-requirements/FR-004-reject-duplicate-client-order-id.md) |
| Every other command, acceptance included | `(orderId, commandId)` | `DeduplicateCommandTask` | [FR-010](../functional-requirements/FR-010-deduplicate-lifecycle-commands.md) |
| Fill, in addition | `(orderId, execId)` | `DeduplicateExecutionTask` | [FR-017](../functional-requirements/FR-017-reject-duplicate-execution.md) |

A repeat is refused and changes nothing. The mechanism, and what a caller is told, is described in
[Idempotence](../../architecture/concepts/idempotence.md).

## How it is verified

- `DuplicateCommandIntegrationTest`: a repeated fill, cancel request and acceptance each answer 409 and write no
  event. For the cancel request also when two deliveries race past the lookup.
- `EventSourcingIntegrationTest`: a fill with a repeated `execId` or `commandId` adds no execution, event or outbox row.
- `ConflictingRepeatIntegrationTest`: over Kafka the same command again is acknowledged without effect, and other
  content under a used id is not taken for a repeat.
- `PersistOrderTaskTest`: a second create with the same key is refused.

## Known gaps

- Archiving removes an order and its keys from the primary, so an id can be used again afterwards.

Capability: [Order Capture](../order-capture.md).
