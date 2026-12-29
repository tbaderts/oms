---
aliases: [functional-requirements/FR-021-replay-orders]
type: Requirement
title: "Reconstruct orders from their events"
description: "Replaying an order's events reproduces the order at any version and matches the live row."
tags: [functional, event-sourcing, replay, time-travel]
status: stable
updated: "2026-12-28T23:17:51Z"
id: "FR-021"
priority: "must"
implementation: "implemented"
capability: "/capabilities/event-sourcing-and-replay.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OrderReplayService.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/EventSourcingIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ExchangeWorkflowIntegrationTest.java"
---
# Reconstruct orders from their events

Each event stores a snapshot, so `replayAt(orderId, version)` is one lookup; the integration tests compare replay with the `orders` row after cancels, rejects, busts and changes of an order tree.

Capability: [event-sourcing-and-replay](../event-sourcing-and-replay.md).
