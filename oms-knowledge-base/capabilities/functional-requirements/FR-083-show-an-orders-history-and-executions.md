---
type: Requirement
title: "Show an order's history and executions"
description: "The detail of an order shows its events with the changed fields, its refused commands, and its fills."
tags: [functional, ui, audit, history, fills]
status: stable
updated: "2026-12-28T23:11:09Z"
id: "FR-083"
priority: "should"
implementation: "implemented"
capability: "/capabilities/admin-ui.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:oms-ui/frontend/src/components/OrderHistory.tsx"
  - resource: "repo:oms-ui/frontend/src/components/OrderExecutions.tsx"
  - resource: "repo:oms-ui/frontend/src/components/OrderHistory.test.tsx"
  - resource: "repo:oms-ui/frontend/src/components/OrderExecutions.test.tsx"
---
# Show an order's history and executions

The detail of an order shows its events with the changed fields, its refused commands, and its fills.

- **Given** an order's detail in the UI,
- **when** the user opens History or Executions,
- **then** they see its events with the changed fields and its refused commands, oldest first, or its fills, newest first.

A client order's Executions tab lists the fills of its market orders.

Capability: [admin-ui](../admin-ui.md).
