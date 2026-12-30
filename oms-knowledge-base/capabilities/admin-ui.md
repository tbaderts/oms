---
type: Capability
title: "Admin UI"
description: "The web screens of the OMS: live blotters and history of orders and executions, order details, the order entry ticket, and the operator tabs."
tags: [ui, blotter, order-entry, order-ticket, order-detail, react, screens]
status: stable
updated: "2026-12-29T00:37:16Z"
maturity: "implemented"
commands: []
features: ["screen:orders", "screen:executions", "screen:orderEntry", "http:/api/config"]
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-ui/frontend/src/App.tsx"
  - resource: "repo:oms-ui/frontend/src/components/StreamingBlotter.tsx"
  - resource: "repo:oms-ui/frontend/src/components/OrderEntry.tsx"
  - resource: "repo:oms-ui/frontend/src/components/DetailModal.tsx"
  - resource: "repo:oms-ui/frontend/src/App.entitlements.test.tsx"
  - resource: "repo:oms-ui/frontend/src/components/OrderEntry.test.tsx"
  - resource: "repo:oms-ui/frontend/src/components/StreamingBlotter.test.tsx"
relations:
  dependsOn: [/architecture/context/oms-ui.md]
---
# Admin UI

Traders and operators follow orders and executions in the browser, look into one order, and enter new orders.

## What each tab offers

| Tab | Who sees it | What it does |
|---|---|---|
| Orders, Executions | every signed-in user | a blotter, **Live** from the stream (the newest rows, 2,000 by default) or **History** page by page |
| Order Entry | who may send `OrderCreateCmd` | a ticket for a new order, with instrument search and price |
| Outbox, Dead letters | operators (`oms-ops`) | stuck messages, and sending them again ([Failure Inspection and Recovery](failure-recovery.md)) |

The UI asks oms-core what the user may do and shows only those tabs. oms-core checks every request again.

## What a user does with a blotter

- **Filter** on fields: several values of an enum, and ranges that are open on one side.
- **Choose columns.** Columns, filters and sorting come from the metamodel. Live offers only the fields that the
  stream carries, which the UI lists in `streamedFields.json`.
- **Open a row.** An order's detail shows its fields, its history with the refused commands, and its
  executions, newest first.
- **Keep working in an outage.** A blotter without a connection keeps its rows, says that they are not live,
  and comes back by itself.

## Actors and use cases of the admin UI

- [UC-011 Work orders in the admin UI](use-cases/UC-011-work-in-admin-ui.md): [Trader](actors/trader.md), [Operations User](actors/operations-user.md)

## Requirements of the admin UI

- [FR-031 Show a live blotter](functional-requirements/FR-031-live-blotter.md)
- [FR-032 Build columns and filters from the metamodel](functional-requirements/FR-032-metamodel-driven-grid.md)
- [FR-081 Reconnect live views by themselves](functional-requirements/FR-081-reconnect-live-views-by-themselves.md)
- [FR-082 Enter an order in the UI](functional-requirements/FR-082-enter-an-order-in-the-ui.md)
- [FR-083 Show an order's history and executions](functional-requirements/FR-083-show-an-orders-history-and-executions.md)
- [FR-084 Keep open details live](functional-requirements/FR-084-keep-open-details-live.md)
- [FR-085 Remember blotter filters](functional-requirements/FR-085-remember-blotter-filters.md)
- [NFR-025 Readable contrast in the UI](non-functional-requirements/NFR-025-readable-contrast-in-the-ui.md)
- [NFR-031 The live blotter keeps up](non-functional-requirements/NFR-031-the-live-blotter-keeps-up.md)

## Interfaces and details of the admin UI

- [User Interface Specification](../ui/admin-ui.md): every screen in detail
- [Order Entry](../ui/order-entry.md): the fields of the ticket
- [Design System](../ui/design-system.md)
- [OMS UI](../architecture/context/oms-ui.md): the component
- [Query API](../domain/interfaces/query-api.md)

## Known gaps of the admin UI

- **The only business command the UI sends is `OrderCreateCmd`.** There is no screen to cancel, replace or place an order, or to bust or correct an execution. Those need an API client.
- The Quotes and Quote Requests tabs are placeholders behind flags that are off ([Quotes](quotes.md)).
