---
aliases: [non-functional-requirements/NFR-005-dead-letter-failed-commands]
type: Requirement
title: "No silently dropped commands"
description: "A command from Kafka that keeps failing is retried and then parked on a dead-letter topic, never dropped."
tags: [non-functional, reliability, kafka, dead-letter]
status: stable
updated: "2026-12-28T23:36:31Z"
id: "NFR-005"
priority: "must"
implementation: "implemented"
capability: "/capabilities/failure-recovery.md"
category: "reliability"
metric: "Commands lost without trace"
target: "0"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/config/KafkaConsumerConfig.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/config/CommandListener.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/commandlog/CommandLogWriter.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/CommandRetryBudgetIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/CommandDeadLetterIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/VenueFactRefusalIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/config/CommandListenerTest.java"
---
# NFR-005 No silently dropped commands

A command from Kafka that keeps failing is retried and then parked on a dead-letter topic, never dropped.

| Category | Metric | Target |
|---|---|---|
| reliability | Commands lost without trace | 0 |

## How it is met

| What happens to the command | Where it ends |
|---|---|
| Temporary failure | Retried with back-off for 2 minutes, then `commands.oms-core.DLT` |
| Failure that a retry cannot cure, unknown type, undecodable bytes | `commands.oms-core.DLT` at once, with the original bytes |
| Lost to a concurrent command | Retried without end |
| Refused by a business rule | Acknowledged, with a `REFUSED` row in the command log |
| Refused fact from the venue, such as a fill or an acceptance | `commands.oms-core.DLT` at once, with the reason |
| Command of an order tree that a dead letter holds | `commands.oms-core.DLT` at once, behind that dead letter |

A decoded command of a handled type also leaves a row in the
[command log](../../domain/model/command-log.md): `APPLIED`, `REFUSED` or `FAILED`. An operator can send a
dead letter again; until then it holds the later commands of its order tree. Both belong to
[Failure Inspection and Recovery](../failure-recovery.md). The policy itself is
[NFR-022](NFR-022-one-kafka-error-policy-in-every-service.md).

## How it is verified

- `CommandRetryBudgetIntegrationTest`: retried for the window, then dead-lettered once.
- `CommandDeadLetterIntegrationTest`: an unhandled type, an unknown type and garbage keep their bytes, and the next
  command is applied.
- `VenueFactRefusalIntegrationTest`: refused venue facts are dead-lettered, repeats are acknowledged.
- `CommandListenerTest`: which refusals are kept, per command type.

## Known gaps

- A command leaves no command-log row when its transaction cannot begin, for example without a database connection, or
  when the commit of an applied command fails. Kafka delivers it again.
- While the database is away for longer than the 2 minutes, no command with a key reaches the dead-letter topic: its hold
  is written first, and that fails. Kafka delivers the command again until the database is back.
- A decoded command of a type that oms-core does not handle has a dead letter, but no command-log row.
- The log row of a refused or failed command can be lost when it cannot be written. The alert
  `oms-command-log-write-failures` reports it. The row of an applied command is part of its transaction.

Capability: [Failure Inspection and Recovery](../failure-recovery.md).
