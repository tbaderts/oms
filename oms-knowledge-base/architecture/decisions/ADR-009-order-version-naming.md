---
type: Decision
id: "ADR-009"
title: "Decision: One Name for the Order Version"
description: "An order and its events call the version `version`, everything that refers to an order's version calls it `orderVersion`, and `eventId` is the id of the event."
decision: one-name-for-the-order-version
tags: [decision, naming, version, event-id, contracts]
status: stable
updated: "2026-12-31T08:37:48Z"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-31T08:37:48Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/AppendedEvent.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OrderEventAppender.java"
  - resource: "repo:oms-core/src/main/resources/db/changelog/039-order-version-names.yaml"
  - resource: "repo:oms-contracts/src/main/avro/OrderMessage.avsc"
  - resource: "repo:tools/okf-check/test/version-names.test.mjs"
---
# Decision: One Name for the Order Version

## Context

The version of an order had seven names: `txNr`, `eventVersion`, `aggregateVersion`, `expectedVersion`,
`sequenceNumber`, `orderVersion` and, in the messages, `eventId`. A reader had to know that `eventId` was no id. The
real id of an event was in no message, so nothing led from a message to its event.

## Decision

| Name | Meaning | Where |
|---|---|---|
| `version` | The version of the thing itself | an order, an order event, `OrderMessage` |
| `orderVersion` | The version of the order that something else refers to | executions, command results, the command log, the outbox |
| `expectedOrderVersion`, `causedByOrderVersion`, `appliedAtOrderVersion`, `reversedAtOrderVersion` | The same, with its role | commands, events, executions |
| `eventId` | The id of the `order_events` row | the three Kafka messages, the order event log |
| `causationId` | The `eventId` of the causing event, as text | commands, events |
| `apiVersion` | The version of the command API | commands |

- **An execution has no version of its own.** A fill, bust or correction is an event of its order. `orderVersion` is
  the order's version at the latest one, and moves with a bust.
- **Events are numbered one at a time**, so within an order tree `eventId` rises in commit order, also with
  several oms-core instances.
- **The contracts were broken once.** The change had no compatible form (policy P-04), and the OMS had only
  development data. Databases are recreated: changelog 039 refuses one that holds orders.

## Why not

- **`version` everywhere.** On an execution it would read as the execution's own version.
- **Only `eventId`, no version.** An id has gaps, so a consumer cannot see that it missed a change, and a correction
  publishes two execution messages with one `eventId`.
- **A UUID as `eventId`.** It has no order, and the event already has an id.
- **Converting old data.** It would have changed stored snapshots on the primary and the replica, for data that nobody
  needs.

## Consequences

- One more database call for each event, because ids are no longer drawn in blocks of 50.
- `version-names.test.mjs` fails the build when a replaced name returns to a main source. The contracts and the
  database columns have tests of their own.
- An external client that still sends `expectedVersion` is not refused: unknown fields are ignored, so its check
  is lost silently.

## Related

[Event Sourcing](../concepts/event-sourcing.md#version-and-event-id),
[Message API](../../domain/interfaces/message-api.md#order-sequence), [ADR-002](ADR-002-event-sourcing.md)
