---
type: Requirement
title: "Enter an order in the UI"
description: "A user can enter and send a new order from a ticket in the UI, and a retry cannot create it twice."
tags: [functional, ui, order-entry, order-ticket]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-082"
priority: "must"
implementation: "implemented"
capability: "/capabilities/admin-ui.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:oms-ui/frontend/src/components/OrderEntry.tsx"
  - resource: "repo:oms-ui/frontend/src/services/orderTicket.ts"
  - resource: "repo:oms-ui/frontend/src/components/OrderEntry.test.tsx"
  - resource: "repo:oms-ui/frontend/src/App.orderEntry.test.tsx"
---
# Enter an order in the UI

A user can enter and send a new order from a ticket in the UI, and a retry cannot create it twice.

- **Given** a user who may create orders,
- **when** they submit the order ticket,
- **then** the new order id is shown; invalid fields are marked and nothing is sent.

A retry after an error keeps the same `clOrdId`, so oms-core refuses a second order. The fields are in [Order Entry](../../ui/order-entry.md).

Capability: [admin-ui](../admin-ui.md).
