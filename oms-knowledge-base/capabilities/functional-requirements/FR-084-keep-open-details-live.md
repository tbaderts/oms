---
type: Requirement
title: "Keep open details live"
description: "An open order or execution detail follows the stream, and an older version never replaces a newer one."
tags: [functional, ui, live-updates, detail]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-084"
priority: "should"
implementation: "implemented"
capability: "/capabilities/admin-ui.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:oms-ui/frontend/src/hooks/useLiveObject.ts"
  - resource: "repo:oms-ui/frontend/src/components/DetailModal.live.test.tsx"
---
# Keep open details live

An open order or execution detail follows the stream, and an older version never replaces a newer one.

- **Given** an open order or execution detail,
- **when** a newer version is streamed,
- **then** the detail shows it; an older version is ignored.

Capability: [admin-ui](../admin-ui.md).
