---
type: Requirement
title: "Refuse commands sent against a stale version"
description: "A command that carries the order version its sender acted on is refused, not applied, when the order has moved on."
tags: [functional, optimistic-locking, stale-version, concurrency]
status: stable
updated: "2026-12-31T08:37:48Z"
id: "FR-050"
priority: "should"
implementation: "implemented"
capability: "/capabilities/order-capture.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-11-14T12:00:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/command/tasks/CheckExpectedOrderVersionTask.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ExpectedVersionIntegrationTest.java"
---
# FR-050 Refuse commands sent against a stale version

A command of any type can name the order version its sender last saw, as `expectedOrderVersion` in its
header. When the order has moved on, the command is refused and not retried. Without an
`expectedOrderVersion` there is no check.

Over Kafka the refusal is acknowledged; a venue answer is kept for an operator instead
([FR-068](FR-068-keep-refused-venue-facts-for-an-operator.md)). Clients read it as `version` of the order
from the [Query API](../../domain/interfaces/query-api.md).

Capability: [order-capture](../order-capture.md).
