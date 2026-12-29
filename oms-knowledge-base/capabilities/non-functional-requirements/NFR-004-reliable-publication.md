---
aliases: [non-functional-requirements/NFR-004-reliable-publication]
type: Requirement
title: "Reliable, ordered event publication"
description: "Every committed order change reaches Kafka at least once, and the messages of one order arrive in order."
tags: [non-functional, reliability, outbox, kafka]
status: stable
updated: "2026-12-28T23:25:34Z"
id: "NFR-004"
priority: "must"
implementation: "implemented"
capability: "/capabilities/event-publication.md"
category: "reliability"
metric: "Committed changes never published, or published out of order for one order"
target: "0. The relay is woken at commit; it polls every 200 ms as a fallback (configured)"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OutboxRelay.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/MessagePublisher.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/OutboxRelayTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OutboxDeadLetterIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OutboxHoldIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OutboxNudgeIntegrationTest.java"
---
# NFR-004 Reliable, ordered event publication

Every committed order change reaches Kafka at least once, and the messages of one order arrive in order.

| Category | Metric | Target |
|---|---|---|
| reliability | Committed changes never published, or published out of order for one order | 0. The relay is woken at commit; it polls every 200 ms as a fallback (configured) |

## How it is met

- The outbox row is written in the command's transaction, and `OutboxRelay` deletes it only after the broker has
  acknowledged the message.
- While the broker cannot be reached, the relay retries without limit. Any other failure that may pass is retried for
  `kafka.error-policy.retry-for` (2 minutes); `kafka.outbox.max-attempts` (50) is only a backstop.
- A message that still fails, or whose failure a retry cannot cure, is dead-lettered and parked. Later messages of the
  same key wait behind it, so order is kept.
- Delivery is at least once. Consumers must tolerate duplicates.

Mechanism: [Event Publication](../event-publication.md).

## How it is verified

- `OutboxRelayTest`: order within a key, deletion only after the acknowledgement, retry window and backstop.
- `OutboxDeadLetterIntegrationTest`: an outage longer than the window loses and dead-letters nothing.
- `OutboxHoldIntegrationTest`: messages behind a parked one are held, other orders go on.
- `OutboxNudgeIntegrationTest`: a commit is published without waiting for the poll.

## Known gaps

- A parked message reaches its topic only when an operator redrives it. The alert `oms-outbox-stuck` reports it.
- No target for the publication delay is agreed.

Capability: [Event Publication](../event-publication.md).
