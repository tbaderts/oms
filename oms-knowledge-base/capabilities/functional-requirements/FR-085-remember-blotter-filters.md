---
type: Requirement
title: "Remember blotter filters"
description: "A user finds their blotter filters and columns again after a reload and when switching between Live and History."
tags: [functional, ui, filters, columns, preferences]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-085"
priority: "could"
implementation: "implemented"
capability: "/capabilities/admin-ui.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:oms-ui/frontend/src/services/savedBlotterState.ts"
  - resource: "repo:oms-ui/frontend/src/services/BlotterStateService.ts"
  - resource: "repo:oms-ui/frontend/src/components/savedFilters.test.tsx"
  - resource: "repo:oms-ui/frontend/src/components/StreamingBlotter.test.tsx"
---
# Remember blotter filters

A user finds their blotter filters and columns again after a reload and when switching between Live and History.

- **Given** a user who filtered a blotter or changed its columns,
- **when** they reload the page or switch between Live and History,
- **then** the same filters and columns apply.

They are kept in the browser, not on the server.

Capability: [admin-ui](../admin-ui.md).
