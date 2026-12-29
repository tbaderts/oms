---
aliases: [functional-requirements/FR-031-live-blotter]
type: Requirement
title: "Show a live blotter"
description: "The UI subscribes to the streaming service over RSocket and keeps the blotter rows in step with incoming orders and executions."
tags: [functional, admin-ui, blotter, live-updates]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-031"
priority: "must"
implementation: "implemented"
capability: "/capabilities/admin-ui.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-ui/frontend/src/services/RSocketStreamingService.ts"
  - resource: "repo:oms-ui/frontend/src/components/StreamingBlotter.tsx"
  - resource: "repo:oms-ui/frontend/src/services/BlotterStateService.ts"
  - resource: "repo:oms-ui/frontend/src/services/savedBlotterState.ts"
  - resource: "repo:oms-ui/frontend/src/services/RSocketStreamingService.test.ts"
  - resource: "repo:oms-ui/frontend/src/services/BlotterStateService.test.ts"
  - resource: "repo:oms-ui/frontend/src/components/StreamingBlotter.test.tsx"
---
# Show a live blotter

The Orders and Executions tabs subscribe to the streaming service and update their rows as events
arrive. A blotter whose stream ends says that its rows are not live and keeps them on screen
([FR-081](FR-081-reconnect-live-views-by-themselves.md)). A filter that the server refuses is shown with
its reason and not tried again until it changes.

Capability: [admin-ui](../admin-ui.md).
