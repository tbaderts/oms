---
aliases: [functional-requirements/FR-024-retry-failed-publication]
type: Requirement
title: "Retry failed publication"
description: "A message that fails to publish stays in the outbox and holds back only its own aggregate; a retryable failure is retried with back-off for a configurable window, then the message is dead-lettered and parked, holding its aggregate until an operator acts."
tags: [functional, event-publication, outbox, retry, dead-letter]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-024"
priority: "must"
implementation: "implemented"
capability: "/capabilities/event-publication.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OutboxRelay.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/OutboxRelayTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/EventSourcingIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OutboxDeadLetterIntegrationTest.java"
---
# Retry failed publication

A message that fails to publish stays in the outbox with its attempt count and its last error. The
later messages of its aggregate (same topic and key) wait; other aggregates go on.

- **A retryable failure** is retried with growing waits until `kafka.error-policy.retry-for` (default
  2 minutes) has passed since it first failed.
- **A failure that cannot succeed**, such as serialization or authorization, is not retried.
- **At the end** the message is written to `<topic>.oms-core.DLT` and parked. It holds its aggregate
  until an operator redrives it ([FR-065](FR-065-redrive-a-stuck-outbox-message.md)).
- **An outage** of the broker or the schema registry costs no attempt and does not start the window, so
  it delays messages but never dead-letters them.
- **A backstop:** a message with `kafka.outbox.max-attempts` (default 50) attempts is dead-lettered.

The error policy of every service is in
[Kafka Messaging](../../architecture/patterns/kafka-messaging.md#error-policy-every-consumer-and-producer).

Capability: [event-publication](../event-publication.md).
