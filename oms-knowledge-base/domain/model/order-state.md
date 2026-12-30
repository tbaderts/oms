---
aliases: [domain/order-state]
type: Domain Concept
title: "Order State"
description: "What each order state (NEW, UNACK, LIVE, FILLED, CXL, REJ, EXP, CLOSED) and cancel state (PCXL, PMOD, CXL, REJ) means, when each lifecycle action is allowed, and the state machine of a client order."
tags: [state-machine, order-lifecycle, cancel-state]
status: stable
updated: "2026-12-28T23:15:39Z"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-contracts/src/main/avro/State.avsc"
  - resource: "repo:oms-contracts/src/main/avro/CancelState.avsc"
  - resource: "repo:oms-core/src/main/java/org/omslab/common/state/OrderStateMachineConfig.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/common/state/CancelStateMachineConfig.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/common/state/OrderStateMachines.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/LifecycleAction.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/tasks/ValidateLifecycleActionTask.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/common/state/StateMachineTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/lifecycle/OrderLifecycleCommandProcessorTest.java"
relations:
  specifies:
    - /capabilities/order-acceptance.md
    - /capabilities/order-rejection.md
    - /capabilities/order-cancellation.md
    - /capabilities/order-replace.md
    - /capabilities/order-expiry-and-close.md
  decidedBy: [ADR-004]
---
# Order State

An order has two state dimensions: `state` (where the order is in its life) and `cancelState`
(where a cancel or replace request stands). Both are Avro enums in `oms-contracts`. This page says what the
values mean and which rules apply; the transitions of a market order are listed on
[Order Lifecycle](../concepts/order-lifecycle.md).

## States

| State | Meaning |
|---|---|
| NEW | Starting point inside a create; never stored |
| UNACK | Accepted by the OMS and sent, not yet acknowledged by the market (pending new) |
| LIVE | Acknowledged by the market and working. A client order is LIVE as soon as the OMS accepts it |
| FILLED | Fully executed (`leavesQty` = 0). A bust can make it LIVE again |
| CXL | Cancelled: the open quantity is gone, fills stay |
| REJ | Refused by the market |
| EXP | Expired: the time in force ran out |
| CLOSED | Terminal: the state does not change again, though a bust or correction still adjusts the quantities |

**CLOSED is the only terminal state.** A FILLED, CXL, REJ or EXP order moves to CLOSED with `OrderCloseCmd`, at
end of day. An operator can also close a LIVE order. There is no state for a partly filled order: it is LIVE with
`cumQty` above 0.

## Cancel states

`cancelState` is null until a request or a cancel arrives.

| Cancel state | Meaning |
|---|---|
| PCXL | Pending cancel: a cancel request waits for the market (on a client order: for its market orders) |
| PMOD | Pending replace: `pendingOrderQty` and `pendingPrice` hold the values asked for |
| CXL | Cancelled by the market, asked for or not; a client order by the OMS, once no market order is open |
| REJ | A cancel or replace request was refused; the order keeps its state and values. A replace that a client order applies at once does not clear it |

`CancelStateMachineConfig` holds the allowed changes, with `NONE` for null:

| From | To | By |
|---|---|---|
| NONE, REJ, CXL, PMOD | PCXL | Cancel request |
| NONE, REJ | PMOD | Replace request |
| PCXL, PMOD | REJ | Request refused |
| PMOD | NONE | Replace confirmed |
| NONE, PCXL | CXL | Cancel by the market |

- A market order can still be cancelled while its replace is pending. A client order takes only one request at a time.
- A cancel by the market is checked against `state` only, so it also ends an order in PMOD or REJ.

## Lifecycle actions

Each lifecycle command is a `LifecycleAction`. `ValidateLifecycleActionTask` checks it against both state
machines; `ApplyLifecycleActionTask` applies it.

| Action | State | Cancel state | Allowed when |
|---|---|---|---|
| ACCEPT | LIVE | | UNACK only |
| REJECT | REJ | | UNACK or LIVE |
| CANCEL | CXL | CXL | LIVE |
| EXPIRE | EXP | | UNACK or LIVE |
| CLOSE | CLOSED | | LIVE, FILLED, CXL, REJ, EXP |
| CANCEL_REQUEST | | PCXL | LIVE with open quantity |
| CANCEL_REJECT | | REJ | PCXL, order not CLOSED |
| REPLACE_REQUEST | | PMOD | LIVE, or UNACK for a market order; nothing pending |
| REPLACE | FILLED if nothing is left open | null | PMOD, order UNACK or LIVE, `pendingOrderQty` not below `cumQty` |
| REPLACE_REJECT | | REJ | PMOD, order not CLOSED |
| CANCEL_CLIENT | CXL | CXL | LIVE client order without open market orders |
| REPLACE_CLIENT | FILLED if nothing is left open | | LIVE client order, change applies at once |

REJECT, CANCEL, EXPIRE, CLOSE and CANCEL_CLIENT also set `leavesQty` to 0. The last two rows and REPLACE_REJECT
have no command of their own: validation puts them in place of CANCEL_REQUEST, REPLACE_REQUEST and
CANCEL_REJECT.

## Market orders

A market order (`leg` MKT, and any order without a leg) runs `OrderStateMachineConfig.product()`.
`OrderStateMachines.forOrder(order)` chooses the machine by the leg. The diagram and the matrix with triggers,
commands and FIX codes are on [Order Lifecycle](../concepts/order-lifecycle.md#6-state-transition-matrix).

## Client orders (SPEC-0022)

A client order (`leg` CLI) is never sent to a venue; its market orders are. It runs
`OrderStateMachineConfig.client()`:

```mermaid
stateDiagram-v2
  [*] --> NEW
  NEW --> LIVE: OrderCreateCmd (leg CLI)
  LIVE --> FILLED: a fill, correction or replace leaves nothing open
  LIVE --> CXL: cancel request, once no market order is open
  LIVE --> EXP: OrderExpireCmd
  LIVE --> CLOSED: OrderCloseCmd
  FILLED --> LIVE: bust or correction that reopens quantity
  FILLED --> CLOSED: OrderCloseCmd (end of day)
  CXL --> CLOSED: OrderCloseCmd (end of day)
  EXP --> CLOSED: OrderCloseCmd (end of day)
  CLOSED --> [*]
```

- **No UNACK and no REJ.** A reject of a market order returns its quantity and never rejects the client order.
- **What a venue reports is refused:** ACCEPT, REJECT, CANCEL, CANCEL_REJECT, REPLACE and REPLACE_REJECT.
- **Cancel and replace requests** go to its open market orders and are resolved by their answers. The rules are
  on [Order Tree Handling](../concepts/order-tree.md#cancelling-a-client-order).

## Related

[State Machine Framework](../../framework/state-machine.md), [Order](order.md), [Execution](execution.md)
(execution status), [Glossary](glossary.md)
