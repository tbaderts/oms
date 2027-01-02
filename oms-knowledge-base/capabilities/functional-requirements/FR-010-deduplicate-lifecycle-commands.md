---
aliases: [functional-requirements/FR-010-deduplicate-lifecycle-commands]
type: Requirement
title: "Ignore redelivered commands"
description: "A command whose commandId the order has already applied is refused without writing anything, on every path, with one typed answer."
tags: [functional, idempotence, duplicate-command, redelivery]
status: stable
updated: "2027-01-02T08:08:37Z"
id: "FR-010"
priority: "must"
implementation: "implemented"
capability: "/capabilities/order-cancellation.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/tasks/DeduplicateCommandTask.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/tasks/LoadOrderTask.java"
  - resource: "repo:oms-core/src/main/resources/db/changelog/006-order-event-command-id.yaml"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderLifecycleIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/CommandIdBackfillMigrationIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/lifecycle/OrderLifecycleCommandProcessorTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ExchangeWorkflowIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/DuplicateCommandIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ConflictingRepeatIntegrationTest.java"
---
# Ignore redelivered commands

Every command except a create names an order and carries a `commandId`, which identifies that one
command. A command whose `commandId` the order has already applied is refused and writes nothing,
whatever path it came by. So a sender can repeat a command after a timeout.

- **REST** answers `409` with the problem type `urn:oms:error:duplicate-command`, the `orderId` and
  the `commandId`. A command other than a create without a `commandId` is refused with `400`.
- **Kafka** acknowledges the record. It is not retried and not dead-lettered.
- **Another command under a used `commandId`** is not a repeat. REST answers `409` with
  `urn:oms:error:conflicting-repeat`; over Kafka a fact of the venue is dead-lettered, and any other command is
  acknowledged. What counts as another command is in
  [Idempotence](../../architecture/concepts/idempotence.md#same-id-other-content).
- **Two copies at the same time:** the second waits for the lock on the order and is then refused.
- **A create** has no order yet. Its key is `(sessionId, clOrdId)`
  ([FR-004](FR-004-reject-duplicate-client-order-id.md)).

Each refusal is in the [command log](../../domain/model/command-log.md) as `REFUSED`. How it works is in
[Idempotence](../../architecture/concepts/idempotence.md).

Capability: [order-cancellation](../order-cancellation.md).
