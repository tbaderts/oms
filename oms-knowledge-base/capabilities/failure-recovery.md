---
type: Capability
title: "Failure Inspection and Recovery"
description: "Finding messages and commands that failed for good, sending them again (redrive), and rebuilding a projection."
tags: [operations, support, dead-letter, redrive, resend, stuck-message, stuck-order, repair]
status: stable
updated: "2026-12-29T00:37:16Z"
maturity: "implemented"
commands: []
features: ["openapi:/admin/outbox/summary", "openapi:/admin/outbox/messages", "openapi:/admin/outbox/messages/{id}", "openapi:/admin/outbox/messages/{id}/redrive", "openapi:/admin/dead-letters", "openapi:/admin/dead-letters/{topic}/records", "openapi:/admin/dead-letters/{topic}/records/{partition}/{offset}/redrive", "screen:outbox", "screen:deadLetters", "http:/actuator/projections"]
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:15Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/admin/OutboxInspector.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/admin/DeadLetterReader.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/admin/OutboxRedriveService.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/admin/CommandRedriveService.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/command/HeldKeys.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/projection/ProjectionRebuilder.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OutboxInspectorIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OutboxRedriveIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/CommandRedriveIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/HeldKeyIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ProjectionRebuildIntegrationTest.java"
---
# Failure Inspection and Recovery

A command or message that fails for good is kept, not dropped. An operator with the role `oms-ops` can see it,
remove the cause and send it again.

## What can get stuck

| Stuck | Because | What waits behind it |
|---|---|---|
| A command in `commands.oms-core.DLT` | it failed for longer than the retry window, or can never succeed | the later commands of its order tree |
| A fact of the venue in the same topic | the order refused it, for example a fill after the order expired | see [Kafka Messaging](../architecture/patterns/kafka-messaging.md#held-behind-a-dead-letter) |
| A message in the outbox | it could not be published | the later messages with its topic and key |

The Outbox and Dead letters tabs of the UI show each one with its error and its content.

## How a redrive works

- **An outbox message:** its retries start again, and the relay publishes it and then what waited behind it.
- **A dead-lettered command** goes back to `commands` unchanged and is applied like any other. If it was applied
  before, it is refused as a duplicate. The later commands of the tree that came over Kafka are dead letters
  too, and each needs its own redrive.
- **In order.** Of one order tree, the oldest dead letter goes first; another one answers `422`.
- **If the cause is still there,** the message is parked or dead-lettered again.

What to do step by step is in the runbooks of the alerts
([oms-dead-letters](../infrastructure/observability.md#oms-dead-letters),
[oms-outbox-stuck](../infrastructure/observability.md#oms-outbox-stuck)).

## How a projection is rebuilt

`POST /actuator/projections/{name}/rebuild` computes the rows of a projection again from the event log and
publishes nothing. The projection's table is locked meanwhile: a fill that waits longer than 3 s for it fails,
and Kafka retries it ([Projections](../architecture/concepts/projections.md)).

## Actors and use cases of failure inspection and recovery

- [UC-024 Recover a stuck message or dead-lettered command](use-cases/UC-024-recover-a-stuck-message-or-dead-lettered-command.md): [Operations User](actors/operations-user.md)

## Requirements of failure inspection and recovery

- [FR-064 Inspect the outbox and dead letters](functional-requirements/FR-064-inspect-the-outbox-and-dead-letters.md)
- [FR-065 Redrive a stuck outbox message](functional-requirements/FR-065-redrive-a-stuck-outbox-message.md)
- [FR-066 Redrive a dead-lettered command](functional-requirements/FR-066-redrive-a-dead-lettered-command.md)
- [FR-067 Hold later commands behind a dead letter](functional-requirements/FR-067-hold-later-commands-behind-a-dead-letter.md)
- [FR-068 Keep refused venue facts for an operator](functional-requirements/FR-068-keep-refused-venue-facts-for-an-operator.md)
- [FR-069 Rebuild a projection from the event log](functional-requirements/FR-069-rebuild-a-projection-from-the-event-log.md)
- [NFR-005 No silently dropped commands](non-functional-requirements/NFR-005-dead-letter-failed-commands.md)
- [NFR-022 One Kafka error policy in every service](non-functional-requirements/NFR-022-one-kafka-error-policy-in-every-service.md)
- [NFR-032 A lost instance does not stop the service](non-functional-requirements/NFR-032-a-lost-instance-does-not-stop-the-service.md)

## Interfaces and details of failure inspection and recovery

- [Command API: redrive](../domain/interfaces/command-api.md#redrive-operator-actions)
- [Query API: outbox and dead letters](../domain/interfaces/query-api.md#operations-outbox-and-dead-letters)
- [Kafka Messaging](../architecture/patterns/kafka-messaging.md): retries, dead letters and holds
- [Outbox Message](../domain/model/outbox-message.md)
- [Projections](../architecture/concepts/projections.md)
- [Observability](../infrastructure/observability.md): metrics, alerts and runbooks

## Known gaps of failure inspection and recovery

- Dead letters of the simulator, of the streaming service and of the event topics can be looked at but not redriven.
- A command that must never be applied can be released only by SQL (TD-30), and an outbox message cannot be discarded.
- A rebuild loads the whole log into memory and holds up fills (TD-19).
- No alert watches the number of held order trees.
