---
type: Specification
title: "Order Tree Handling"
description: "How a client order and the market orders placed from it form an order tree: parent and root ids, placement, how fills, rejects and busts roll up, how cancel and replace requests fan out, locking and Kafka keys."
tags: [order-tree, client-order, market-order, quantities, order-replace, order-cancellation]
status: stable
updated: "2026-12-31T08:37:48Z"
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/tree/TreeLock.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/tree/RippleToParentTask.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/tree/ParentEffects.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/tree/FanOutToChildrenTask.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/tree/PendingRequestResolver.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/tree/ClientLimit.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/place/OrderPlaceCommandProcessor.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/place/tasks/ValidatePlacementTask.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/tasks/ValidateLifecycleActionTask.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/repository/OrderRepository.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/tree/ParentEffectsTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/tree/PendingRequestResolverTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderPlaceIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderTreeRippleIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ExecutionTreeRippleIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ClientCancelFanOutIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ClientReplaceIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ClientReplaceTwoInstanceIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderTreeConcurrencyIntegrationTest.java"
relations:
  specifies:
    - /capabilities/client-order-working.md
    - /capabilities/order-cancellation.md
    - /capabilities/order-replace.md
---
# Order Tree Handling

An **order tree** is a client order (the parent) and the market orders placed from it (its children, or
slices). Fills and rejects go **up** to the client order; cancel and replace requests go **down** to the
market orders. Every change to a tree runs under one lock and in one transaction.

```mermaid
flowchart TB
    C["Client order C (leg CLI)<br/>root of the tree, never sent to a venue"]
    M1["Market order C-1 (leg MKT)<br/>parent = C, root = C"]
    M2["Market order C-2 (leg MKT)<br/>parent = C, root = C"]
    V["Venue"]
    C -->|"place, cancel, replace price"| M1
    C -->|"place, cancel, replace price"| M2
    M1 -.->|"fills, rejects, cancels"| C
    M2 -.->|"fills, rejects, cancels"| C
    M1 <--> V
    M2 <--> V
```

## Why client and market orders are separate

The client's instruction and the desk's orders in the market have different lives. One client order can be
worked in several slices, and a venue that rejects a slice must not reject the client. So the client order
keeps the instruction and the total, and each market order has its own state, price and venue.

| Kind of order | `leg` | `parentOrderId` | State machine | Sent to a venue |
|---|---|---|---|---|
| Client order | `CLI` | none | `OrderStateMachineConfig.client()`: LIVE at once, never UNACK or REJ | never |
| Placed market order | `MKT` | the client order | `OrderStateMachineConfig.product()` | yes |
| Standalone market order | `MKT` | none | `product()` | yes |

A create without `leg` gives a standalone market order. `OrderStateMachines.forOrder` picks the machine; the
transitions are on [Order Lifecycle](order-lifecycle.md) and
[Order State](../model/order-state.md#client-orders-spec-0022).

## Parent id and root id

Three columns of the `orders` table make the tree: `leg`, `parentOrderId` and `rootOrderId`. There is no
separate tree table.

- **A root names itself** as `rootOrderId`, and so does a standalone order. `SetOrderStateTask` sets a missing
  root or leg.
- **The root never changes** after creation. Locking relies on this.
- **Depth is two.** Placing from a market order is refused by `ValidatePlacementTask`. Creating an order
  directly under a client order is refused by the order rule `no-market-order-under-client-order`, because it
  would bypass the quantity check of a placement.
- `order_events` has `root_order_id`, and `caused_by_order_id` with `caused_by_order_version`: which event on
  another order caused this one. `executions` has `root_order_id` too.

## Placing a market order

`OrderPlaceCmd` places part of a client order in the market. `OrderPlaceCommandProcessor` runs one pipeline in
one transaction, so a refused placement leaves nothing behind.

| The placement is refused when | Checked by |
|---|---|
| the order is not a client order, or is not LIVE | `ValidatePlacementTask` |
| a cancel or replace is pending on the client order | `ValidatePlacementTask` |
| the quantity is not positive, or exceeds the unplaced quantity | `ValidatePlacementTask` |
| the price is not positive, or a LIMIT order has no price | `ValidatePlacementTask` |
| the type or price is beyond the client's limit | `ClientLimit` |
| the time in force is GOOD_TILL_CANCEL | `ValidatePlacementTask` |
| the market order would expire at once | `BuildMarketOrderTask` |

**The market order** takes side, instrument, account and session from the client order. Type, price, time in
force and destination come from the command, or else from the client order. Its `clOrdId` is the client's plus
`-n`, its `expireTime` is never later than the client's, and with type MARKET it has no price.

**The client order** gets `placeQty` plus the placed quantity, and a `PLACE` event that names the market
order's `NEW_ORDER` event.

## Effects of a market order on its client order

`RippleToParentTask` runs last in the pipelines for lifecycle commands, fills and execution changes. It
applies what `ParentEffects` says and records the client order's own event.

| On the market order | On the client order | Client event |
|---|---|---|
| Acknowledged | nothing | none |
| Fill | `cumQty`, `notional`, `avgPx` and `leavesQty` follow; FILLED when nothing is open. `placeQty` stays | `PARTIAL_FILL` or `FILL`, by the client's own open quantity |
| Reject, cancel, expiry | `placeQty` falls by the market order's open quantity; the state stays | `CHILD_REJ`, `CHILD_CXL`, `CHILD_EXP` |
| Replace confirmed | `placeQty` moves by the change of `orderQty` | `CHILD_REPLACE` |
| Cancel or replace refused | nothing moves | `CHILD_CXL_REJ`, `CHILD_REPLACE_REJ` |
| Execution busted or whacked | `cumQty`, `notional`, `avgPx` fall; FILLED goes back to LIVE when quantity reopens; `placeQty` falls only when the market order is CXL, REJ, EXP or CLOSED | `CHILD_EXEC_BUST` |
| Execution corrected | the same fields move by the difference, both ways between LIVE and FILLED | `CHILD_EXEC_CORRECT` |
| Closed | nothing, but it can answer a pending request | none |

- **A venue reject never rejects the client order.** The quantity is free to be placed again.
- **A finished client order** (CXL, EXP, CLOSED) keeps its state and `leavesQty` 0 when a market order
  changes later. Its `placeQty` and `cumQty` still move.
- **A correction is refused** if it would lift the client's executed or placed quantity above its `orderQty`.

## Quantities across the tree

A client order's quantities are the totals of its market orders. The fields of one order are on
[Order Quantities](../model/order-quantities.md).

- `cumQty` = Σ `cumQty` of the market orders; `notional` is summed the same way.
- `placeQty` = Σ (`cumQty` + `leavesQty`) of the market orders. A slice that is cancelled after a part fill
  counts only for its fills. An administrative close is the exception, see [Known gaps](#known-gaps-of-order-trees).
- `avgPx` = `notional` / `cumQty`, with 8 decimals, HALF_EVEN.
- **Unplaced quantity** = `orderQty` − `placeQty` − the increases that pending replaces of market orders ask
  for (`OrderRepository.sumPendingIncreases`). It bounds new placements and increases of a market order.
- **The client's `orderQty`** cannot go below `cumQty`, nor below `placeQty` plus those pending increases.
- **Pre-trade exposure counts a tree once**, through its client order (`OrderRepository.sumOpenExposure`).

## Worked example of placing, filling and rejecting

A client buys 1,000. The desk places 500 and later 400.

| Step | Client `placeQty` | `cumQty` | `leavesQty` | `avgPx` | Client state |
|---|---|---|---|---|---|
| Client order created | 0 | 0 | 1,000 | | LIVE |
| Place 500 | 500 | 0 | 1,000 | | LIVE |
| Fill 300 @ 100.00 | 500 | 300 | 700 | 100.00 | LIVE |
| Fill 150 @ 100.50 | 500 | 450 | 550 | 100.16666667 | LIVE |
| Fill 50 @ 101.00, slice FILLED | 500 | 500 | 500 | 100.25 | LIVE |
| Place 400 | 900 | 500 | 500 | 100.25 | LIVE |
| Venue rejects the 400 | 500 | 500 | 500 | 100.25 | LIVE |

After the last step 500 are unplaced again.

## Price limit of the client order

No market order may do worse for the client than the client's limit (`ClientLimit`, SPEC-0178). The rule
applies when the client order is LIMIT or STOP_LIMIT and has a price.

- **Price:** at most the limit for BUY and SUBSCRIBE; at least the limit for SELL, SELL_SHORT and REDEEM.
- **Type:** MARKET, MARKET_ON_CLOSE and STOP orders have no limit, so they are refused.
- **Not compared:** prices of type DISCOUNT, SPREAD and YIELD, where a higher number is not a higher price.

It is checked on a placement, and on a replace request of a market order that moves the price. An order that
is already beyond the limit can still be made smaller. What the venue reports is not checked.

## Cancelling a client order

A cancel request on a client order is a request to cancel all its open market orders.

1. **No open market order:** the client order goes to CXL at once.
2. **Open market orders:** `FanOutToChildrenTask` puts the client order and each open market order in
   cancel state PCXL, in one transaction. Market orders that the venue has not acknowledged are included.
3. **Each answer** of the venue is recorded on the client order.
4. **The last answer** resolves the client order (`PendingRequestResolver`), as a second client event:
   - no market order is open: CXL, `leavesQty` 0, the fills stay;
   - otherwise: cancel state REJ, event `CXL_REJ` and a notice. The client order keeps its state: LIVE, or for
     example FILLED when the fills completed it meanwhile.

A fill that completes a market order, its expiry or its close counts as its answer. The request is refused
while an open market order still waits for the venue's answer to a request of its own.

## Replacing a client order

A client order can change its quantity and its price.

- **Quantity:** applies at once, event `REPLACE`. No market order is asked. To make a slice smaller, replace
  the market order.
- **Price with open LIMIT or STOP_LIMIT market orders:** the client order goes to PMOD with `pendingPrice`, and
  each of those market orders is asked for the new price. After the last answer the client order takes the
  price (`REPLACE`), unless a market order that is still working refused it. Then the client keeps the old
  price (`REPLACE_REJ`, cancel state REJ), also if other market orders took the new one.
- **Only refusals since the latest request count.** `PendingRequestResolver` looks for a `CHILD_REPLACE_REJ` of the
  client order with a higher version than its `REPLACE_REQUEST`. It does not compare event ids: each oms-core instance
  takes them in blocks, so they do not follow commit order.
- **Price without such market orders:** applies at once.
- **A new price is refused** while an open market order still waits for the venue's answer to a request of its own.
- **Both in one request:** the quantity applies at once and only the price waits.

## Requests that a tree refuses

- **On a client order:** accept, reject, cancel, cancel reject, replace confirmation and fills. A venue
  reports these about market orders.
- **While a client request is pending:** a placement, a second cancel or replace of the client order, and a
  cancel or replace request of one of its market orders.
- **While an open market order waits for the venue's answer to a request of its own:** a cancel request or a new
  price for the client order. A new quantity alone is allowed.
- **On a market order:** an increase beyond the client's unplaced quantity.

Expire and close do not cascade. Each order of the tree gets its own command from the expiry poll or from end
of day ([Order Expiry and Close](../../capabilities/order-expiry-and-close.md)).

## Locking a tree

Every command that changes an order of a tree locks the root's row first, then the order's (`TreeLock`). Writes
to one tree therefore run one after the other, and different trees run in parallel. A fan-out saves the market
orders under the root's lock without locking each row. The full lock order and the optimistic version check are
on [Transaction Handling](../../architecture/patterns/transaction-handling.md).

## Events and Kafka messages of a tree

Each order that a command changes gets its own [order event](../model/order-event.md) and its own message on
`oms_orders`, all in the command's transaction. A fill of a placed market order gives two order events and two
order messages.

- **The Kafka key is `rootOrderId`**, so all messages of a tree are in order on one partition.
- **Execution messages exist only for the market order.** The client order has no execution rows.
- **One `commandId` can be stored once per order**, so the market order and the client order both carry it. The
  event that resolves a pending request is stored without it.

## Reading a tree

`GET /api/query/orders/{orderId}/tree` returns the root and its market orders as a flat list, root first, then
by creation (`OrderQueryService.findTree`). Pass the **root's** id: the id of a market order returns only that
order. Rebuild the hierarchy from `parentOrderId`. Orders of accounts that the reader may not see are left out.
Order search also filters on `rootOrderId` and `parentOrderId`
([Query API](../interfaces/query-api.md)).

In oms-ui, the Executions tab of a root order shows the fills of the whole tree.

## Known gaps of order trees

- **Closing a working market order strands its open quantity** (TD-37). `OrderCloseCmd` on a LIVE market order does
  not lower the client's `placeQty`, so that quantity cannot be placed again. Found in the code, not tested.
- **A create can name a parent that is a market order or does not exist.** It is stored with that parent, and
  nothing goes up the tree. A `rootOrderId` in a create is not checked either.
- **An unanswered replace can keep quantity reserved** (TD-38). If a market order is filled, rejected, expires or is closed
  while a replace to a higher quantity is pending, it stays in PMOD, and the increase still counts as a pending one. The
  client order has that much less to place, until the venue refuses the replace. Once the market order is CLOSED, also by
  end of day, that refusal is not accepted any more and the quantity stays reserved. Found in the code, not tested.
- **Retention archives per order, not per tree** (TD-42). If a client order is archived before a market order, later
  changes of the market order no longer reach it. Inferred from the code, not tested.
- **A STOP_LIMIT placement without a price** is not refused when the client order has none either. Nor is a STOP or
  STOP_LIMIT placement without a stop price: `OrderPlaceCmd` has no field for one, so it comes from the client order.
- **oms-ui has no tree view and cannot place a market order.**
- Not built: automatic placement, manual allocation (`allocQty` is never set), deeper trees, and one market
  order for several client orders ([Planned Allocation and Booking](planned-allocation-and-booking.md)).

## Related documents

[Working client orders](../../capabilities/client-order-working.md),
[Order Capture](../../capabilities/order-capture.md),
[Order Replace](../../capabilities/order-replace.md),
[Order Cancellation](../../capabilities/order-cancellation.md),
[Glossary](../model/glossary.md)
