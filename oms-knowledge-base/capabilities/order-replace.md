---
type: Capability
title: "Order Replace"
description: "Amending a working order's quantity or price (FIX OrderCancelReplaceRequest): built for quantity and price, on market orders through the venue and on client orders (SPEC-0023)."
tags: [replace, amend, order-lifecycle, order-tree]
status: draft
updated: "2026-12-28T10:16:00Z"
maturity: "partial"
commands: ["OrderReplaceRequestCmd", "OrderReplaceCmd"]
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "/domain/concepts/order-replace.md"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/lifecycle/LifecycleAction.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/lifecycle/tasks/ValidateLifecycleActionTask.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/lifecycle/tasks/ApplyLifecycleActionTask.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/tree/FanOutToChildrenTask.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/tree/PendingRequestResolver.java"
---
# Order Replace

## Summary

A working order's quantity and price can be amended (SPEC-0023). A market order asks the venue and
waits for its answer; a client order changes its quantity at once and carries a price change to its
open market orders. Other fields, and a new `clOrdId` per replace, are not built.

## Actors

The desk or client (`OrderReplaceRequestCmd`); the venue (`OrderReplaceCmd`, or `OrderCancelRejectCmd`
to refuse).

## Behaviour

- **A market order** (leg MKT, or no leg): the request sets cancelState PMOD with `pendingOrderQty`
  and `pendingPrice`, event `REPLACE_REQUEST`.
  - **The venue confirms** (`OrderReplaceCmd`): the pending values become `orderQty` and `price`,
    `leavesQty` = `orderQty` − `cumQty`, event `REPLACE`. A quantity down to what is filled makes a
    LIVE order FILLED.
  - **The venue refuses** (`OrderCancelRejectCmd` while PMOD): cancelState REJ, pending values
    dropped, event `REPLACE_REJ`.
  - Never below `cumQty`, never a replace that changes nothing, never while a cancel or replace is
    pending. A price only for priced order types (LIMIT, STOP_LIMIT).
  - **Placed from a client order:** an increase must fit the client's unplaced quantity, less other
    pending increases; a pending increase is reserved against placements too. The confirmed change
    moves the client's `placeQty` (`CHILD_REPLACE`). A new price must keep to the client order's limit
    ([Order Capture](order-capture.md#client-orders-and-market-orders), SPEC-0178). It is checked only when
    the price moves, so an order already beyond the limit can still be made smaller. The venue's
    confirmation is not checked.
- **A client order** (leg CLI):
  - **Quantity:** applies at once (`REPLACE`), never below `placeQty` or `cumQty`. No market order is
    asked.
  - **Price, with open market orders:** the client goes PMOD with `pendingPrice`, and each open market
    order is asked for the price (PMOD, `REPLACE_REQUEST` caused by the client's event). Each answer
    is recorded on the client (`CHILD_REPLACE`, `CHILD_REPLACE_REJ`). After the last answer the
    client takes the price if every market order accepted (`REPLACE`), else keeps it with cancelState
    REJ (`REPLACE_REJ`).
  - **Price, without open market orders:** applies at once (`REPLACE`).
  - One cancel or replace at a time on a client order. While one is pending, no market order can be
    placed from it.
  - A price change is refused while an open market order awaits the venue's answer to a request of
    its own.
  - A price change goes only to market orders whose type carries a price (LIMIT, STOP_LIMIT).
  - While it is pending, its market orders take no cancel or replace of their own.
  - A quantity decrease must still cover `placeQty` plus the market orders' pending increases.
  - Only a market order still working that refused keeps the client's old price: one filled in full
    has answered, whatever the venue says after.
- The [exchange simulator](../architecture/context/exchange-simulator.md) confirms a pending quantity
  at least what it has filled, and refuses one below it ("Too late to replace").

## Use cases

- [UC-017 Replace a working order](use-cases/UC-017-replace-order.md)

## Requirements

- [FR-036 Replace (amend) orders](functional-requirements/FR-036-replace-orders.md)
- [FR-059 Keep market orders within the client order's limit](functional-requirements/FR-059-respect-client-limit.md)

## Interfaces and domain

[Command API](../domain/interfaces/command-api.md), [Kafka Topics](../domain/interfaces/message-api.md),
[Query API](../domain/interfaces/query-api.md); [Order State](../domain/model/order-state.md),
[Order Event Log](../domain/model/order-event.md).

## Detailed specifications

- [Replace, Cancel and Reject Operations](../domain/concepts/order-replace.md): §4 and §5 are built for
  quantity and price on two-level trees; the rest of the document is design.

## Known gaps

- Only `orderQty` and `price`; no `clOrdId`/`origClOrdId` chain.
- Trees deeper than two levels.

## Verification

`MarketOrderReplaceIntegrationTest`, `ClientReplaceIntegrationTest`, `PendingRequestResolverTest`,
`ExchangeEngineReplaceTest`. Conventions: [Testing Patterns](../delivery/testing.md).
