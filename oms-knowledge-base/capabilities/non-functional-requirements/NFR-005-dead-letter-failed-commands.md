---
aliases: [non-functional-requirements/NFR-005-dead-letter-failed-commands]
type: Requirement
title: "No silently dropped commands"
description: "A command from Kafka that keeps failing is retried and then parked on a dead-letter topic, never dropped."
tags: [non-functional, reliability]
status: draft
updated: "2026-12-25T15:48:00Z"
id: "NFR-005"
priority: "must"
implementation: "implemented"
capability: "/capabilities/order-capture.md"
category: "reliability"
metric: "Commands lost without trace"
target: "0"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/example/oms/config/KafkaConsumerConfig.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/CommandRetryBudgetIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/CommandDeadLetterIntegrationTest.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/config/CommandListener.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/config/CommandListenerTest.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/admin/CommandRedriveService.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/CommandRedriveIntegrationTest.java"
---
# No silently dropped commands

| Category | Metric | Target |
|---|---|---|
| reliability | Commands lost without trace | 0 |

Exponential back-off, then `<topic>.<service>.DLT` via `DeadLetterPublishingRecoverer`. Unsupported command
types also reach the DLT. A command refused by its business rules is acknowledged, not
retried. The exception is a fact the venue reports (a fill, accept, reject, cancel, cancel reject
or replace): refused, and not a repeat of something applied, it is sent to the DLT at once with the
reason, so that an operator can redrive or book it (SPEC-0135).

Every command also leaves a row in the command log (`APPLIED`, `REFUSED`, `FORBIDDEN` or `FAILED`, SPEC-0046), so
nothing is lost without trace. Tested end to end: `CommandRetryBudgetIntegrationTest` (back-off, then
`commands.oms-core.DLT`), `CommandDeadLetterIntegrationTest` (undecodable and unhandled records reach `commands.oms-core.DLT`
with their bytes) and `CommandListenerTest`.

A dead-lettered command is not stuck there (SPEC-0099). An operator with the role `oms-ops`
**redrives** one record of `commands.oms-core.DLT` by partition and offset
(`POST /api/command/admin/dead-letters/{topic}/records/{partition}/{offset}/redrive`, or **Redrive**
in the Dead letters tab). Its original key, value and non-DLT headers are written back to
`commands`, with the header `oms-redrive-of`, and the command listener processes it like any
command. A repeated redrive is refused there as a duplicate (FR-010) and logged `REFUSED`.
The dead letter holds its order tree until then: later commands of the tree are not applied ahead of it
(SPEC-0149, `HeldKeyIntegrationTest`; [Kafka Messaging](../../architecture/patterns/kafka-messaging.md#held-behind-a-dead-letter)).
Each redrive call leaves a `REDRIVE` row of its own (SPEC-0146). Tested by `CommandRedriveIntegrationTest`.

Capability: [order-capture](../order-capture.md).
