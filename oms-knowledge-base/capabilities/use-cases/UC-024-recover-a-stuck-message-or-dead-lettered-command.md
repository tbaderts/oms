---
type: Use Case
title: "Recover a stuck message or dead-lettered command"
description: "An operator finds a message that failed for good, removes the cause and sends it again."
tags: [use-case, support, dead-letter, redrive, stuck-order]
status: stable
updated: "2026-12-28T23:16:14Z"
id: "UC-024"
actors: [/capabilities/actors/operations-user.md]
capability: "/capabilities/failure-recovery.md"
---
# UC-024 Recover a stuck message or dead-lettered command

An operator finds a message that failed for good, removes the cause and sends it again.

Capability: [failure-recovery](../failure-recovery.md). Actors: [Operations User](../actors/operations-user.md).

## Preconditions

- The operator has the role `oms-ops`.
- An alert, or a question about an order, points to a stuck message.

## Main Flow

1. The operator opens the Outbox or the Dead letters tab and finds the message, its error and its content.
2. The operator removes the cause.
3. The operator redrives the message. For several dead letters of one order tree, the oldest comes first.
4. The OMS publishes an outbox message and then what waited behind it. It applies a command; the commands held
   behind that one are dead letters too, and each is redriven in turn.

## Alternative Flows

- The cause is still there: the message is parked or dead-lettered again.
- A redrive out of order is refused.
- The venue reported a fill that the order can never take, for example after it expired: the operator books it outside the OMS and releases the hold.
- A projection is wrong: the operator rebuilds it from the event log.

## Postconditions

- The message is handled, nothing waits behind it, and the command log says who redrove it.

## Requirements

- [FR-064 Inspect the outbox and dead letters](../functional-requirements/FR-064-inspect-the-outbox-and-dead-letters.md)
- [FR-065 Redrive a stuck outbox message](../functional-requirements/FR-065-redrive-a-stuck-outbox-message.md)
- [FR-066 Redrive a dead-lettered command](../functional-requirements/FR-066-redrive-a-dead-lettered-command.md)
- [FR-067 Hold later commands behind a dead letter](../functional-requirements/FR-067-hold-later-commands-behind-a-dead-letter.md)
- [FR-068 Keep refused venue facts for an operator](../functional-requirements/FR-068-keep-refused-venue-facts-for-an-operator.md)
- [FR-069 Rebuild a projection from the event log](../functional-requirements/FR-069-rebuild-a-projection-from-the-event-log.md)
- [NFR-005 No silently dropped commands](../non-functional-requirements/NFR-005-dead-letter-failed-commands.md)
- [NFR-022 One Kafka error policy in every service](../non-functional-requirements/NFR-022-one-kafka-error-policy-in-every-service.md)
