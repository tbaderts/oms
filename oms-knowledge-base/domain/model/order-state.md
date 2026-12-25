---
aliases: [domain/order-state]
type: Domain Concept
title: "Order State"
description: "The order states and cancel states, what each means, and the transitions the state machine and lifecycle actions allow as built."
tags: [state-machine, order-lifecycle, cancel-state]
status: draft
updated: "2026-12-25T15:48:00Z"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-contracts/src/main/avro/State.avsc"
  - resource: "repo:oms-contracts/src/main/avro/CancelState.avsc"
  - resource: "repo:oms-core/src/main/java/org/example/common/state/OrderStateMachineConfig.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/lifecycle/LifecycleAction.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/lifecycle/tasks/ValidateLifecycleActionTask.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/execution/tasks/DetermineOrderStateTask.java"
  - resource: "repo:oms-core/src/test/java/org/example/common/state/StateMachineTest.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/service/lifecycle/OrderLifecycleCommandProcessorTest.java"
---
# Order State

An order has two state dimensions: `state` (where the order is in its life) and `cancelState`
(where a cancel request stands). Both are Avro enums in `oms-contracts`.

## States

| State | Meaning |
|---|---|
| NEW | Initial state before the OMS has taken responsibility |
| UNACK | Accepted by the OMS, not yet acknowledged by the market |
| LIVE | Acknowledged by the market and working |
| FILLED | Fully executed (`leavesQty` = 0) |
| CXL | Open quantity cancelled |
| REJ | Refused by the market |
| CLOSED | Terminal: nothing more happens to the order (administrative close, or end of day for a finished order) |
| EXP | Expired: the time in force ran out; closed at end of day |

## Cancel states

| Cancel state | Meaning |
|---|---|
| PCXL | A cancel request is pending at the market (on a client order: at its market orders) |
| CXL | The market confirmed the cancel |
| REJ | The market refused the cancel or replace request; the order keeps its state and values |
| PMOD | A replace request is pending, with `pendingOrderQty` and `pendingPrice` (SPEC-0023) |

## Transitions as built

Every processor obtains its configuration through `OrderStateMachines.forOrder(order)`, which
chooses it by the order's `leg` (SPEC-0022). A **market order** (`leg` MKT, and any order without a
leg) runs the product configuration (`OrderStateMachineConfig.product()`, SPEC-0029):

```mermaid
stateDiagram-v2
  [*] --> NEW
  NEW --> UNACK: OrderCreateCmd
  UNACK --> LIVE: OrderAcceptCmd
  UNACK --> REJ: OrderRejectCmd
  LIVE --> FILLED: ExecutionCreateCmd (leavesQty = 0)
  LIVE --> CXL: OrderCancelCmd
  LIVE --> REJ: OrderRejectCmd
  UNACK --> EXP: OrderExpireCmd
  LIVE --> EXP: OrderExpireCmd
  LIVE --> CLOSED: OrderCloseCmd
  FILLED --> LIVE: EXEC_BUST that reopens quantity (SPEC-0044)
  FILLED --> CLOSED: OrderCloseCmd (end of day)
  CXL --> CLOSED: OrderCloseCmd (end of day)
  REJ --> CLOSED: OrderCloseCmd (end of day)
  EXP --> CLOSED: OrderCloseCmd (end of day)
  CLOSED --> [*]
```

- A partial fill keeps the order LIVE (no transition is asked of the state machine).
- Lifecycle actions (`LifecycleAction`): **REJECT** → REJ and closes the open quantity, stores the
  reason; **CANCEL** → CXL with cancelState CXL and closes the open quantity; **CANCEL_REQUEST**
  sets cancelState PCXL on a LIVE order with open quantity and no pending cancel, state unchanged;
  **CANCEL_REJECT** sets cancelState REJ when a cancel is pending, state unchanged (on a PMOD order
  it is **REPLACE_REJECT**); **EXPIRE** → EXP and closes the open quantity; **CLOSE** → CLOSED and
  closes any open quantity.
- Replace actions (SPEC-0023): **REPLACE_REQUEST** sets cancelState PMOD with the pending values on a
  LIVE (or, for a market order, UNACK) order with nothing pending; **REPLACE** applies the pending
  values, clears them and the cancel state, and makes a LIVE order FILLED when nothing is left open;
  **REPLACE_REJECT** sets cancelState REJ and drops the pending values; **REPLACE_CLIENT** applies a
  client order's change at once. None changes the state otherwise.
- EXP and CLOSED are reached through `OrderExpireCmd`/`OrderCloseCmd` and the scheduled expiry poll
  (every time in force, by `expireTime`, SPEC-0089) and end of day ([Order Expiry and Close](../../capabilities/order-expiry-and-close.md)).
- CLOSED is the only terminal state. The former `simplified()` and `extended()` configurations are
  removed.
- **FILLED → LIVE** (SPEC-0044) exists only for a bust that reopens quantity. The bust processing
  that takes it is SPEC-0030. An acknowledgement never takes it: the lifecycle action `ACCEPT`
  requires UNACK in `ValidateLifecycleActionTask` (SPEC-0046), so an ACK on a FILLED order is refused.
- **Cancel-state rules as configuration** (SPEC-0044). `CancelStateMachineConfig` holds the
  cancel-state transitions over a `Node` enum, where `NONE` stands for a null cancel state:
  - NONE, REJ, CXL or PMOD → PCXL;
  - PCXL → REJ;
  - NONE or PCXL → CXL;
  - NONE or REJ → PMOD, and PMOD → REJ or NONE (SPEC-0023).

  `ValidateLifecycleActionTask` consults it for the cancel and replace actions, together with
  the order-level conditions: LIVE with open quantity for a request, not CLOSED for a reject.
- **Execution status** (SPEC-0044), a third small machine in `ExecutionStatusMachineConfig`:
  APPLIED → BUSTED or CORRECTED, then CORRECTED → BUSTED. See [Execution](execution.md).

### Client orders (SPEC-0022)

A **client order** (`leg` CLI) is never sent to a venue; its market orders are. It runs
`OrderStateMachineConfig.client()`:

```mermaid
stateDiagram-v2
  [*] --> NEW
  NEW --> LIVE: OrderCreateCmd (leg CLI)
  LIVE --> FILLED: a market order's fill leaves nothing open
  LIVE --> CXL: OrderCancelRequestCmd, no market order open; or the last cancel answer (SPEC-0023)
  LIVE --> EXP: OrderExpireCmd
  LIVE --> CLOSED: OrderCloseCmd
  FILLED --> LIVE: kept for busts (SPEC-0030)
  FILLED --> CLOSED: OrderCloseCmd (end of day)
  CXL --> CLOSED: OrderCloseCmd (end of day)
  EXP --> CLOSED: OrderCloseCmd (end of day)
  CLOSED --> [*]
```

- **No UNACK and no REJ.** Its market orders' rejects return quantity but never reject it.
- **Venue-side actions are refused:** ACCEPT, REJECT, CANCEL, CANCEL_REJECT, REPLACE and
  REPLACE_REJECT.
- **A cancel request.** Without an open market order it becomes **CANCEL_CLIENT**: CXL with
  cancelState CXL, open quantity closed, never PCXL. With open market orders it fans out (SPEC-0023):
  the client and each open market order go PCXL.
- **A replace request.** A quantity change applies at once; a price change with open market orders
  fans out (PMOD with `pendingPrice`); otherwise it becomes **REPLACE_CLIENT**.
- **Resolution** (`PendingRequestResolver`). The market order answer that leaves none pending
  resolves the client in the same transaction: a cancel → CXL (cancelState CXL, nothing open) when no
  market order is left open, else cancelState REJ; a replace → the pending price applies when every
  market order still working accepted, else cancelState REJ. Any market order event under a pending
  client may resolve it (an administrative CLOSE included), and a market order filled in full counts
  as answered.
- **Guards while pending.** No placement from the client, and no fan-out while an open market order
  has its own request pending.
- **FILLED is reached by the ripple.** `RippleToParentTask` moves the client order when a market
  order's fill brings its `leavesQty` to 0, in that fill's transaction. A client order outside LIVE
  keeps its state when a market order changes: only its quantities and event log record it. See
  [Order Capture](../../capabilities/order-capture.md#client-orders-and-market-orders).

## Differences from the Order Lifecycle specification

[Order Lifecycle Management](../concepts/order-lifecycle.md) is marked stable but describes
transitions the code does not have:

| Specification | As built |
|---|---|
| §4.2 NEW → REJ when validation fails | Invalid orders are not stored; the command fails (400) |
| §4.3 NEW → CXL, cancel before send | No such transition; cancel requests need a LIVE order |
| §4.6 UNACK → FILLED, immediate fill | No such transition; fills need a LIVE order |
| §9.3 duplicate acks ignored | Refused as an invalid transition (no change, but a failure response); over Kafka acknowledged when it repeats a `commandId`, otherwise dead-lettered (SPEC-0135) |
| §9.4 fill without acknowledgment is processed | Refused until the order is LIVE; over Kafka the refused fill is dead-lettered and holds the accept behind it; an operator redrives both (SPEC-0135, SPEC-0149) |
| §4.10 LIVE → EXP when the venue sends ExecType=C after a cancel request | The OMS expires the order itself when its `expireTime` passes (expiry poll, end of day); a venue's ExecType=C arrives as `OrderExpireCmd` |
| §4.11 LIVE → CLOSED, administrative close | As specified; also FILLED/CXL/REJ/EXP → CLOSED at end of day |

## Related

- [Order Lifecycle Management Specification](../concepts/order-lifecycle.md) (full specification)
- [State Machine Framework](../../framework/state-machine.md)
- [Order](order.md), [Glossary](glossary.md)
