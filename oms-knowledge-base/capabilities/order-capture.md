---
type: Capability
title: "Order Capture"
description: "Taking a new client order into the OMS: validation, identity, initial state, persistence and the first event."
tags: [order-capture, orders, commands]
status: draft
updated: "2026-12-28T11:47:37Z"
maturity: "implemented"
commands: ["OrderCreateCmd", "OrderPlaceCmd"]
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/command/OrderCreateCommandProcessor.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/api/CommandController.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/config/CommandListener.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/place/OrderPlaceCommandProcessor.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/tree/RippleToParentTask.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/tree/TreeLock.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/tree/ClientLimit.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderPlaceIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderTreeRippleIntegrationTest.java"
---
# Order Capture

## Summary

The OMS takes responsibility for a client order when it accepts an `OrderCreateCmd`. The order is
validated, given an OMS `orderId`, put in state UNACK (waiting for the market) and recorded; a
client order (`leg` CLI) is put in state LIVE instead and stays in the OMS (SPEC-0022).

## Actors

Client systems and traders (via the [Command API](../domain/interfaces/command-api.md) or the `commands` topic).

## Behaviour

`OrderCreateCommandProcessor` runs a task pipeline:
`ValidateOrderTask` (the declared order rules of [FR-002](functional-requirements/FR-002-validate-new-orders.md), including a known and active instrument and account, SPEC-0102, and last the account's pre-trade limits of [FR-057](functional-requirements/FR-057-enforce-pre-trade-limits.md), SPEC-0103) → `AssignOrderIdTask` → `SetOrderStateTask` (NEW → UNACK, quantities, SLA
checkpoints) → `PersistOrderTask` → `PublishOrderEventTask`. Any failure rolls the whole command
back. See [Task Orchestration Framework](../framework/task-orchestrator.md) and
[its diagrams](../architecture/illustrations/task-orchestration-diagrams.md).

Every order gets a `leg` and a `rootOrderId` (its own id for a root). An order created without a
leg is a **market order** (`leg` MKT), sent to the venue: NEW → UNACK, as every order was before
SPEC-0022.

### Client orders and market orders

Since SPEC-0022 the desk can also work an order.

**The client order.** An `OrderCreateCmd` with `leg` CLI creates a client order. The OMS accepts it
and keeps it: NEW → LIVE, `placeQty` 0, never sent to a venue (its own state configuration in
`OrderStateMachines`).

**Placing a market order.** `OrderPlaceCmd(orderId, orderQty[, ordType, price, timeInForce,
exDestination])` places a market order for part of the client order (`OrderPlaceCommandProcessor`).
It runs in one transaction:
1. The tree's root is locked (`TreeLock`).
2. The placement is checked against the unplaced quantity (`orderQty − placeQty`) and the client
   order's limit.
3. The market order is built: leg MKT, `parentOrderId` and `rootOrderId` the client order. It copies
   the client's side, instrument, account and session, and its `clOrdId` is the client's plus `-n`.
4. It is sent to the venue like any market order.
5. The client's `placeQty` grows, and a `PLACE` event names the market order's `NEW_ORDER`.

**What the command answers.**
- **Applied:** REST answers 201 with the market order's id.
- **Refused:** a 400 problem detail (`urn:oms:error:placement-refused`) for over-placement, a
  non-positive quantity, a target that is not a LIVE client order, or a price or order type beyond the
  client order's limit. An unknown target is a 404
  problem detail (`urn:oms:error:not-found`).
- **Redelivered:** a duplicate, found before any check, so it answers 409 (or a duplicate on Kafka)
  even after the first placement used up the quantity. The client's `(order_id, command_id)` key is
  the backstop.
- **The market order** gets a `clOrdId` that skips any suffix its session already holds. With
  `ordType` MARKET it carries no price.
- **When the client order has finished** (cancelled, expired, closed), its market orders' later
  changes update its `placeQty` and `cumQty` but leave its `leavesQty` at 0. End of day expires it
  before them.

**The client's limit (SPEC-0178).** A client order of type LIMIT or STOP_LIMIT has its `price` as its
limit, and none of its market orders may do worse for the client:
- **Price:** at most the limit for BUY and SUBSCRIBE, at least the limit for SELL, SELL_SHORT and REDEEM.
  A placement without a price takes the client's. The limit in force counts, also after a replace.
- **Order type:** MARKET, MARKET_ON_CLOSE and STOP carry no limit, so they are refused.
- **Not compared:** prices of type YIELD, DISCOUNT and SPREAD, where a higher number is not a higher price.
- **No limit:** a MARKET, MARKET_ON_CLOSE or STOP client order takes any type and any positive price.

The rule is `ClientLimit`; a replace of a market order's price uses it too ([Order Replace](order-replace.md)).

**Rippling up.** Every later change of a market order reaches its client order in the same
transaction, under the root lock (`RippleToParentTask`):

| Market order | Client order | Client event |
|---|---|---|
| Fill | `cumQty` += `lastQty`; `leavesQty`; `avgPx` over the tree's fills; FILLED at 0 | `PARTIAL_FILL`, `FILL` |
| Venue reject | `placeQty` −= its open `leavesQty` | `CHILD_REJ` |
| Cancel | `placeQty` −= its open `leavesQty` | `CHILD_CXL` |
| Expiry | `placeQty` −= its open `leavesQty` | `CHILD_EXP` |
| Replace confirmed | `placeQty` += its `orderQty` change | `CHILD_REPLACE` |
| Cancel or replace refused | nothing moves; recorded | `CHILD_CXL_REJ`, `CHILD_REPLACE_REJ` |
| Execution busted or whacked (SPEC-0030) | `cumQty` −= its `lastQty`; `avgPx` over the tree's applied executions; FILLED → LIVE when quantity reopens; `placeQty` −= it only when the market order is finished (CXL, EXP, REJ, CLOSED) and does not reopen it | `CHILD_EXEC_BUST` |
| Execution corrected (SPEC-0030) | `cumQty` and `avgPx` by the change; LIVE ↔ FILLED; `placeQty` by the change only on a finished market order; refused if the client would be overfilled | `CHILD_EXEC_CORRECT` |

An answer that leaves no market order pending also resolves the client's own cancel or replace
(`PendingRequestResolver`, SPEC-0023), as a second client event in the same transaction.

**Requests downward (SPEC-0023).**
- A cancel request on a client order with no open market order cancels it at once: CXL, no PCXL.
- With open market orders, it fans out: the client and each open market order go PCXL, each market
  order's `CXL_REQUEST` caused by the client's. When the last answers, the client is CXL if none is
  left open, else cancelState REJ ([Order Cancellation](order-cancellation.md)).
- A replace changes a client's quantity at once; a price change fans out the same way
  ([Order Replace](order-replace.md)).

**What a client order refuses.**
- Venue-side commands (accept, reject, cancel, cancel reject, replace, fill): they address market
  orders.
- A second cancel or replace while one is pending.
- A placement while a cancel or replace is pending on it.
- A cancel or replace of one of its market orders while its own request is pending.
- A cancel or price change that would fan out while one of its open market orders awaits the venue's
  answer to a request of its own.
- A quantity below its executed quantity, or below its placed quantity plus pending increases.

**Not built:** manual allocation, and trees deeper than
two levels. Quantities follow the
[Order Quantity Calculations](../domain/concepts/order-quantity-calculations.md) paper.

## Use cases

- [UC-001 Submit a new order](use-cases/UC-001-submit-order.md)

## Requirements

- [FR-001 Accept new orders](functional-requirements/FR-001-accept-new-orders.md)
- [FR-002 Validate new orders](functional-requirements/FR-002-validate-new-orders.md)
- [FR-057 Enforce pre-trade limits per account](functional-requirements/FR-057-enforce-pre-trade-limits.md)
- [FR-059 Keep market orders within the client order's limit](functional-requirements/FR-059-respect-client-limit.md)
- [FR-003 Record order creation as an event](functional-requirements/FR-003-record-order-creation.md)
- [FR-004 Reject duplicate client order ids](functional-requirements/FR-004-reject-duplicate-client-order-id.md)
- [NFR-001 Idempotent command handling](non-functional-requirements/NFR-001-idempotent-command-handling.md)
- [FR-050 Refuse commands sent against a stale version](functional-requirements/FR-050-refuse-stale-version-commands.md)

## Interfaces and domain

[Command API](../domain/interfaces/command-api.md), [Kafka Topics](../domain/interfaces/message-api.md); [Order](../domain/model/order.md), [Order State](../domain/model/order-state.md).

## Detailed specifications

- [Order Lifecycle Management Specification](../domain/concepts/order-lifecycle.md)
- [Domain Model Organization](../domain/model/domain-model.md)
- [Validation Rules Framework](../framework/validation-engine.md)
- [OpenAPI Contracts and Code Generation](../architecture/patterns/contract-first-codegen.md)
- [Error Handling](../framework/exception-handling.md)
- [Order Entry](../ui/order-entry.md) — the OMS UI tab that captures a new order and sends it as an `OrderCreateCmd`

## Known gaps

- The generic predicate-based validation framework described in [Validation Rules](../framework/validation-engine.md)
  is not built; order rules are a declared list (`OrderRules`, SPEC-0102) evaluated by `ValidateOrderTask`.
- Differences from [Order Lifecycle](../domain/concepts/order-lifecycle.md), which reads as current behaviour:
  - §4.2 "NEW → REJ (Validation Failed)": an invalid order is not persisted in state REJ; the command
    fails with 400 and nothing is stored.
  - §4.3 "NEW → CXL (Cancel Before Send)": not possible; the standard state machine has no NEW → CXL
    and a cancel request requires a LIVE order.

## Verification

`CommandControllerWebMvcTest`, `CommandListenerTest`, `ValidateOrderTaskTest`, `SetOrderStateTaskTest`, `PersistOrderTaskTest`, `PublishOrderEventTaskTest`. Conventions: [Testing Patterns](../delivery/testing.md).
