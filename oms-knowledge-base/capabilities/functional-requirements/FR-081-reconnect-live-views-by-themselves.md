---
type: Requirement
title: "Reconnect live views by themselves"
description: "After a lost connection the live views reconnect by themselves and show what they missed."
tags: [functional, ui, reconnect, blotter, outage]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-081"
priority: "should"
implementation: "implemented"
capability: "/capabilities/admin-ui.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:oms-ui/frontend/src/services/RSocketStreamingService.ts"
  - resource: "repo:oms-ui/frontend/src/services/RSocketStreamingService.reconnect.test.ts"
  - resource: "repo:oms-ui/frontend/src/components/StreamingBlotter.test.tsx"
  - resource: "repo:oms-ui/frontend/src/components/OrderExecutions.test.tsx"
---
# Reconnect live views by themselves

After a lost connection the live views reconnect by themselves and show what they missed.

- **Given** a live view whose streaming connection is lost,
- **when** the service is reachable again,
- **then** the UI reconnects with growing waits, subscribes again and replaces its rows with a new snapshot.

The blotter keeps its old rows meanwhile and marks them as not live.

Capability: [admin-ui](../admin-ui.md).
