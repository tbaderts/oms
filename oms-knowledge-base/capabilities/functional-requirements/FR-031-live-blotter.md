---
aliases: [functional-requirements/FR-031-live-blotter]
type: Requirement
title: "Show a live blotter"
description: "The UI subscribes to the streaming service over RSocket and keeps the blotter rows in step with incoming orders and executions."
tags: [functional, admin-ui]
status: draft
updated: "2026-12-27T16:35:40Z"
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
---
# Show a live blotter

Grid preferences (columns, filters) are kept per domain object type in the browser's local storage. The whole filter is
kept, with both bounds of a range and every rule on a field, and the Live and the History blotter share it (SPEC-0171).

A blotter whose stream ends says that its rows are not live, keeps them on screen, and subscribes again by itself until it
works (SPEC-0174). A filter that the server refuses is not tried again until it is changed.

Capability: [admin-ui](../admin-ui.md).
