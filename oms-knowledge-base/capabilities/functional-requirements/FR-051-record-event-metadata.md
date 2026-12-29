---
type: Requirement
title: "Record who, where and what changed on every event"
description: "Every order event records the correlation and causation ids of the causing command, the principal and source, and a field-by-field diff of the change."
tags: [functional, audit, event-log, who-changed-what]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-051"
priority: "should"
implementation: "implemented"
capability: "/capabilities/event-sourcing-and-replay.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-11-14T12:00:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OrderChanges.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OrderEventAppender.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/EventMetadataIntegrationTest.java"
---
# FR-051 Record who, where and what changed on every event

Every order event records the correlation and causation ids of the causing command, the principal and source, and a field-by-field diff of the change.

Events carry `correlation_id`, `causation_id`, `principal`, `source` and `changes` (`{"field": {"from", "to"}}`), see [Order Event](../../domain/model/order-event.md).

Capability: [event-sourcing-and-replay](../event-sourcing-and-replay.md).
