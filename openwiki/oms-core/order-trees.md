---
type: concept
title: "Order Trees: Client and Market Orders"
description: How oms-core models desk-worked orders as a client order (leg CLI) with market orders (leg MKT) placed from it; placement, the root-first lock, the upward ripple of fills, rejects, cancels and busts, and the downward fan-out of cancel and replace, and the client's price limit (SPEC-0022, SPEC-0023, SPEC-0030, SPEC-0178).
tags: [oms-core, order-trees, client-order, market-order, placement, cancel, replace, concurrency]
verified:
  - by: openwiki/0.11.0
    at: 2026-12-30T17:27:07.520Z
sources:
  - id: openwiki-source-885445c340bae7408a9987f1
    resource: repo://oms-core/src/main/java/org/omslab/core/service/command/HeldKeys.java
  - id: openwiki-source-ee9c6b66a65bbe2d84a0ca10
    resource: repo://oms-core/src/main/java/org/omslab/core/service/lifecycle/tasks/ValidateLifecycleActionTask.java
  - id: openwiki-source-5d9413fe471502adb2f51b2f
    resource: repo://oms-core/src/main/java/org/omslab/core/service/place/OrderPlaceCommandProcessor.java
  - id: openwiki-source-4565f71b5db405b671b8fd2c
    resource: repo://oms-core/src/main/java/org/omslab/core/service/place/tasks/BuildMarketOrderTask.java
  - id: openwiki-source-1e919a915c02eff4eab55468
    resource: repo://oms-core/src/main/java/org/omslab/core/service/place/tasks/RecordPlacementTask.java
  - id: openwiki-source-5c6ef5ad7710d7f527bff32e
    resource: repo://oms-core/src/main/java/org/omslab/core/service/place/tasks/ValidatePlacementTask.java
  - id: openwiki-source-3630536a689d641f081dd101
    resource: repo://oms-core/src/main/java/org/omslab/core/service/tree/ClientLimit.java
  - id: openwiki-source-a1338cb431764f95501095de
    resource: repo://oms-core/src/main/java/org/omslab/core/service/tree/FanOutToChildrenTask.java
  - id: openwiki-source-9d6445c34eae3f7da844cdfe
    resource: repo://oms-core/src/main/java/org/omslab/core/service/tree/ParentEffects.java
  - id: openwiki-source-08f3322d734b7d9bee95ca06
    resource: repo://oms-core/src/main/java/org/omslab/core/service/tree/PendingRequestResolver.java
  - id: openwiki-source-2174109f7063346e6ec6e77f
    resource: repo://oms-core/src/main/java/org/omslab/core/service/tree/RippleToParentTask.java
  - id: openwiki-source-9b34b954f9c01adf9d215554
    resource: repo://oms-core/src/main/java/org/omslab/core/service/tree/TreeLock.java
generated: { by: "openwiki/0.11.0", at: "2026-12-30T17:27:07.520Z" }
---

# Order Trees: Client and Market Orders

An order tree has two levels:

- a **client order** (leg `CLI`): the client's intent, which the desk works. It stays in the OMS and
  is never sent to a venue;
- **market orders** (leg `MKT`): slices of it sent to a venue, each with `parentOrderId` = the
  client order and `rootOrderId` = the client's root.

An order created without a leg is a standalone market order, its own root, and behaves as before
trees existed: it goes NEW→UNACK and the venue works it. The exchange simulator only works orders
with leg `MKT`. The concept is described in `oms-knowledge-base/domain/concepts/order-grouping.md`
and the quantity rules in `order-quantity-calculations.md`.

## Quantities on a client order

| Field | Meaning on a client order |
|---|---|
| `orderQty` | What the client asked for |
| `placeQty` | Quantity placed in the market through its market orders (open or filled) |
| `orderQty − placeQty` | Unplaced quantity: what the desk may still place |
| `cumQty` | Sum of its market orders' fills |
| `leavesQty` | `orderQty − cumQty` |
| `avgPx` | Fill-weighted average of its market orders' fills |

A client order has **no executions** of its own; fills stay on the market orders. It is LIVE as
soon as the OMS accepts it and goes FILLED when its market orders' fills cover it (see the client
state machine on [Order Lifecycle and Execution Processing](order-and-execution-flows.md)).

## Placing a market order: `OrderPlaceCmd`

`OrderPlaceCmd` carries the client `orderId` and an `orderQty`, and optionally `ordType`, `price`,
`timeInForce` and `exDestination`. `OrderPlaceCommandProcessor` runs one transaction:

| Task | Does |
|---|---|
| `PlaceOrderTask` | Locks the client order, root first |
| `DeduplicateCommandTask`, `CheckExpectedVersionTask` | As for every command, on the client order |
| `ValidatePlacementTask` | The target is a LIVE `CLI` order; the quantity is positive and at most the unplaced quantity (a market order's pending quantity increase counts as reserved); no cancel or replace is pending on the client; a price is positive, and a LIMIT needs one; type and price keep to the client's limit (below); GTC is refused |
| `BuildMarketOrderTask` | The market order: leg `MKT`, the client's side, instrument, account and session, `clOrdId` = the client's plus `-<n>`; type, price, TIF and venue from the command or the client; an expire time never later than the client's |
| `SetOrderStateTask`, `PersistOrderTask`, `PublishOrderEventTask` | As for any new market order: UNACK, saved, `NEW_ORDER`, staged to `oms_orders` for the venue |
| `RecordPlacementTask` | The client's `placeQty` grows by the market order's `orderQty`; a `PLACE` event names the market order's `NEW_ORDER` |

Because the placement is checked under the root lock, two placements cannot both pass the
over-placement check against the same unplaced quantity. The `PLACE` event carries the command id
under the client order's key, so a redelivered placement is a 409 duplicate even after the first one
used up the quantity. The REST answer is 201 with the new market order's id; a refused placement is
a 404 (no such client order) or 400 `urn:oms:error:placement-refused`.

### The client's limit

A client order of type LIMIT or STOP_LIMIT with a price limits every market order placed from it
(`ClientLimit`, SPEC-0178):

- **Price:** for BUY and SUBSCRIBE a market order's price is at most the client's; for SELL,
  SELL_SHORT and REDEEM it is at least the client's.
- **Type:** a type without a limit price, such as MARKET, is refused.
- **Not compared:** prices quoted as DISCOUNT, SPREAD or YIELD, where a higher number is not a higher
  price.

A placement beyond the limit is refused with `placement-refused`. The price check also applies when a
market order's own price is replaced. It looks only at a price that changes, so an order already
beyond the limit can still be made smaller.

## The root-first lock

A change to a market order changes its client order in the same transaction. `TreeLock.lock(orderId)`
therefore takes the root's row lock before the member's, for every command that changes a tree
member (create, place, accept, fill, bust, reject, cancel, replace, expire, close):

- writes to one tree run one after the other, and different trees run in parallel;
- every transaction locks in the same order, so none can wait on another in reverse;
- a standalone order is its own root and is locked once.

The order version (`txNr`) stays as the safety net against a stale read. The locked root is kept in
the task context (`TreeLock.ROOT`) for the ripple.

### Held trees

`TreeLock` serialises writes within a transaction. Across the command boundary, a command that is
dead-lettered holds its whole tree: while `held_command_keys` carries a row for a tree's root, later
commands for that tree are not applied, so none runs ahead of the dead-lettered one (`HeldKeys`,
SPEC-0149). The row goes when the dead letter has been redriven and handled; a redriven command is
applied although its tree is held. This is a command-intake concern — see
[Command Intake and Dispatch](command-processing.md) — but it is tree-granular, so it complements the
root lock for ordering a tree's commands.

## Upward: a market order's change ripples to its client

`RippleToParentTask` runs last in the lifecycle, fill and execution-lifecycle pipelines, after the
market order's own event is recorded, so the cause's version is known. `ParentEffects` decides what
the change means for the client:

| Market order change | Client order effect | Client event |
|---|---|---|
| Fill, partial or full | `cumQty += lastQty`, `leavesQty`, `avgPx`; FILLED when nothing open | `PARTIAL_FILL` / `FILL` |
| Venue reject | `placeQty −=` the market order's open quantity | `CHILD_REJ` |
| Cancel (asked for or not) | `placeQty −=` open quantity | `CHILD_CXL` |
| Expiry | `placeQty −=` open quantity | `CHILD_EXP` |
| Cancel refused | quantities unchanged | `CHILD_CXL_REJ` |
| Replace confirmed | `placeQty` moves by the `orderQty` change | `CHILD_REPLACE` |
| Replace refused | quantities unchanged | `CHILD_REPLACE_REJ` |
| Bust, whack or correction of a fill | `cumQty`, `avgPx`, state both ways; `placeQty` when the market order is finished | `CHILD_EXEC_BUST` / `CHILD_EXEC_CORRECT` |
| Acknowledgement, request, close | nothing | — |

The client's event stores `caused_by_order_id` and `caused_by_version`, naming the market order
event that caused it (see [Event Log and Versioning](event-log-and-versioning.md)). A client order
that is already finished keeps its state; its quantities still change and the event records it.

```mermaid
sequenceDiagram
  participant V as Venue (simulator)
  participant Core as oms-core
  participant M as Market order M1
  participant C as Client order C

  V->>Core: Kafka commands / ExecutionCreateCmd (M1, 400)
  Core->>C: TreeLock: lock root C
  Core->>M: lock M1, fill: cumQty 400, PARTIAL_FILL v3
  Core->>C: ripple: cumQty 400, avgPx, PARTIAL_FILL (caused by M1:v3)
  Note over Core: one transaction, both orders staged to oms_orders
  V->>Core: Kafka commands / OrderRejectCmd (M2)
  Core->>C: placeQty -= M2 open quantity, CHILD_REJ
```

Both orders are published on `oms_orders`, keyed by `rootOrderId`, so consumers see the tree's
changes on one partition in order.

## Downward: a client's cancel or replace fans out

`ValidateLifecycleActionTask` decides whether a request on a client order completes at once or fans
out, and `FanOutToChildrenTask` carries it down in the same transaction, after the client's own
event is recorded:

- **Cancel request, no open market order:** the client is cancelled at once (`CANCEL_CLIENT`: CXL,
  `leavesQty` 0). Its fills stay in `cumQty`.
- **Cancel request with open market orders:** the client goes PCXL (`CXL_REQUEST`) and stays LIVE.
  Every open market order goes PCXL with a `CXL_REQUEST` caused by the client's event, and is
  published with PCXL: that is the venue cancel request.
- **Replace, quantity only:** applied at once (`REPLACE_CLIENT`) when the new quantity is at least
  `placeQty` plus the market orders' pending increases, and at least `cumQty`; the unplaced quantity
  absorbs it. Below that it is refused:
  which market order gives up quantity is the desk's decision.
- **Replace with a price change and open priced market orders:** the client goes PMOD with
  `pendingPrice`, and each open market order goes PMOD with the same pending price and is published:
  the venue replace request. Without open priced market orders, the price applies at once.
- **One request at a time:** a cancel or replace on a client order whose cancel or replace is
  pending is refused, and a market order whose client has a request pending refuses its own. A client
  request that would fan out is also refused while one of its open market orders awaits the venue's
  answer to a request of its own.

```mermaid
sequenceDiagram
  participant D as Desk (REST)
  participant Core as oms-core
  participant V as Venue (simulator)

  D->>Core: OrderCancelRequestCmd (client C)
  Core->>Core: C: PCXL, CXL_REQUEST
  Core->>Core: FanOutToChildrenTask: M1, M2 -> PCXL, CXL_REQUEST (cause C)
  Core->>V: Kafka oms_orders / M1 (PCXL), M2 (PCXL)
  V->>Core: Kafka commands / OrderCancelCmd (M1)
  Core->>Core: M1 CXL, ripple: C placeQty down, CHILD_CXL, M2 still pending
  V->>Core: Kafka commands / OrderCancelRejectCmd (M2)
  Core->>Core: M2 cancelState REJ, ripple: CHILD_CXL_REJ
  Core->>Core: PendingRequestResolver: nothing pending, M2 open -> C cancelState REJ, CXL_REJ
```

## Resolving the client's request

`PendingRequestResolver` runs in the transaction of each answer that ripples up, under the root lock,
so exactly one answer resolves the request: the one that leaves no market order pending.

- **Cancel (PCXL):** no market order open and the client LIVE → the client is cancelled (CXL,
  cancelState CXL, `leavesQty` 0, `CXL` event). Otherwise — a market order still open (its cancel was
  refused, or a bust reopened one) or the client no longer LIVE — the client takes cancelState REJ
  with a `CXL_REJ` event, its `placeQty` reflecting what was cancelled. A new cancel request then
  fans out to the still-open market orders only.
- **Replace (PMOD):** a working market order that refused → the client keeps its price, cancelState
  REJ. Otherwise the pending price becomes the client's price.
- A market order filled in full while its cancel is pending counts as answered.

The resolution is the client's second event for the same command, recorded with
`appendFollowUpEvent`, without the command id the first event already holds.

## Reading a tree

`GET /api/query/orders/{rootOrderId}/tree` returns the root and every order whose `rootOrderId` is
it, as a flat list, root first, in creation order. Rebuild the hierarchy from `parentOrderId`. See
[Query API and Projections](query-api-and-projections.md).

## Tests

In `oms-core/src/test/java/org/omslab/core/integration` (most extend
`AbstractOrderTreeIntegrationTest`):

- Placement: `OrderPlaceIntegrationTest`, `PlacementLimitIntegrationTest`.
- Ripple: `OrderTreeRippleIntegrationTest`, `ExecutionTreeRippleIntegrationTest`.
- Fan-out and replace: `ClientCancelFanOutIntegrationTest`, `ClientReplaceIntegrationTest`,
  `MarketOrderReplaceIntegrationTest`.
- Concurrency: `OrderTreeConcurrencyIntegrationTest`, `TreeRequestConcurrencyIntegrationTest`.
- Schema and queries: `OrderTreeMigrationIntegrationTest`, `OrderTreeQueryIntegrationTest`,
  `OrderRepositoryTreeIntegrationTest`.

Related: [Command Intake and Dispatch](command-processing.md),
[Exchange Simulator](../services/exchange-simulator.md).
