---
type: Requirement
title: "Hold later commands behind a dead letter"
description: "After a command is dead-lettered, later commands for the same order tree wait until it is redriven, so none overtakes it."
tags: [functional, operations, dead-letter, ordering, held]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-067"
priority: "must"
implementation: "implemented"
capability: "/capabilities/failure-recovery.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/command/HeldKeys.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/HeldKeyIntegrationTest.java"
---
# Hold later commands behind a dead letter

After a command is dead-lettered, later commands for the same order tree wait until it is redriven, so none overtakes it.

- **Given** a dead-lettered command,
- **when** later commands for the same order tree arrive over Kafka,
- **then** they are not applied until the dead letters are redriven in their original order, while other orders go on.

The later commands are dead-lettered too; over REST they are answered with `409`. Redriving one before an earlier one of its tree is refused with `422`. The mechanism is in [Kafka Messaging](../../architecture/patterns/kafka-messaging.md).

Capability: [failure-recovery](../failure-recovery.md).
