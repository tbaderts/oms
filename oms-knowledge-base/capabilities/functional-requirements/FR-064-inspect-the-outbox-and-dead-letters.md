---
type: Requirement
title: "Inspect the outbox and dead letters"
description: "An operator can list unpublished outbox messages and dead-lettered Kafka records with their state and error, and read the content they carry, without changing anything."
tags: [functional, operations, outbox, dead-letter, support]
status: stable
updated: "2026-12-28T23:31:22Z"
id: "FR-064"
priority: "must"
implementation: "implemented"
capability: "/capabilities/failure-recovery.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/admin/OutboxInspector.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/admin/DeadLetterReader.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OutboxInspectorIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/DeadLetterReaderIntegrationTest.java"
---
# Inspect the outbox and dead letters

An operator can list unpublished outbox messages and dead-lettered Kafka records with their state and error, and read the content they carry, without changing anything.

- **Given** stuck, held or dead-lettered messages,
- **when** an operator opens the Outbox or the Dead letters view,
- **then** each message is listed with its state or its failure, its position, and its payload in the detail if it carries one; reading changes nothing.

An outbox message is `PENDING`, `STUCK` or `HELD`. Messages of orders and new fills are pointers without a payload: their record is built when the relay publishes them. A dead letter that is not Avro is shown as text or hex. Dead-letter topics are read without a consumer group, so no offset is committed.

Capability: [failure-recovery](../failure-recovery.md).
