---
aliases: [oms-concepts/order-lifecycle]
type: Specification
title: "Order Lifecycle"
description: "Every state transition of a market order from NEW to CLOSED: what triggers it, the command and FIX ExecType behind it, the cancel flow, expiry, and edge cases such as late rejects and fills before the acknowledgement."
tags: [order-lifecycle, state-machine, fix, order-cancellation]
status: stable
version: "2.0"
updated: "2026-12-28T23:21:35Z"
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/common/state/OrderStateMachineConfig.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/LifecycleAction.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/OrderLifecycleCommandProcessor.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/tasks/ValidateLifecycleActionTask.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/tasks/ApplyLifecycleActionTask.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/command/tasks/SetOrderStateTask.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/common/state/OrderLifecyclePageTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/common/state/OrderStateMachineConfigTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/lifecycle/OrderLifecycleCommandProcessorTest.java"
relations:
  specifies:
    - /capabilities/order-acceptance.md
    - /capabilities/order-rejection.md
    - /capabilities/order-cancellation.md
    - /capabilities/order-replace.md
    - /capabilities/order-expiry-and-close.md
  decidedBy: [ADR-002, ADR-004]
---
# Order Lifecycle

This page owns the state transitions of a **market order**, the order that a venue works. The state machine is
`OrderStateMachineConfig.product()`; `OrderLifecyclePageTest` in oms-core fails when sections 3 or 6 differ from
it. What each state means, the cancel states, and the shorter lifecycle of a client order are on
[Order State](../model/order-state.md).

## 1. Pipeline of a lifecycle command

Every change after creation runs through a task pipeline and appends one order event. Accept, reject, cancel,
cancel request, cancel reject, replace, expire and close share `OrderLifecycleCommandProcessor`; each is a
`LifecycleAction`. Its pipeline:

1. Lock the order, the root of its tree first.
2. Refuse a repeated `commandId`.
3. Check the expected version, when the command names one.
4. Validate the action against the state and cancel state (`ValidateLifecycleActionTask`).
5. Apply and save it, and record the event.
6. Carry the change to the other orders of the [order tree](order-tree.md).

Fills and execution changes have pipelines of their own: [Execution Reporting](execution-reporting.md).

## 2. Finished orders and the terminal state

An order is **working** in UNACK or LIVE. It is **finished** in FILLED, CXL, REJ or EXP: nothing is open, but the
state can still change. **CLOSED** is the only terminal state. A bust or correction still changes the quantities
of a closed order, never its state.

NEW is only the starting point inside a create. A stored market order is at least UNACK.

## 3. State diagram of a market order

```mermaid
stateDiagram-v2
    [*] --> NEW: Order Created

    NEW --> UNACK: Order Accepted by the OMS

    UNACK --> LIVE: Market Acknowledges
    UNACK --> REJ: Market Rejects
    UNACK --> EXP: Time in Force Expired

    LIVE --> LIVE: Partial Fill
    LIVE --> FILLED: Complete Fill
    LIVE --> CXL: Canceled by the Market
    LIVE --> REJ: Late Reject
    LIVE --> EXP: Time in Force Expired
    LIVE --> CLOSED: Administrative Close

    FILLED --> LIVE: Bust Reopens Quantity

    FILLED --> CLOSED: End of Day
    CXL --> CLOSED: End of Day
    REJ --> CLOSED: End of Day
    EXP --> CLOSED: End of Day

    CLOSED --> [*]
```

**Not transitions.** The state machine refuses these, though a reader who knows FIX may expect them:
- NEW → REJ: a create that fails validation is refused and nothing is stored.
- NEW → CXL and UNACK → CXL: an order can be canceled only once the market has acknowledged it.
- NEW → LIVE, NEW → FILLED and UNACK → FILLED: a fill needs a LIVE order, so the acknowledgement comes first.

## 4. Transitions in detail

### Create and refused create

A create that passes the order rules and the pre-trade limits is stored as UNACK with event `NEW_ORDER`, and is
published for the venue. `cumQty` is 0 and `leavesQty` is `orderQty` (`SetOrderStateTask`).

A refused create stores no order and no event. The refusal is kept in the
[command log](../model/command-log.md), except for a REST body that breaks the contract. Over REST the caller also gets a 400 with the reason, even for a repeated
`clOrdId`; over Kafka the sender gets no answer. The rules are in
[FR-002](../../capabilities/functional-requirements/FR-002-validate-new-orders.md) and
[FR-057](../../capabilities/functional-requirements/FR-057-enforce-pre-trade-limits.md).

### Acknowledgement by the market

`OrderAcceptCmd` moves UNACK → LIVE, event `ACK`, and stamps `marketAckTime` with the time the command arrived.
It is refused in any other state. So an acknowledgement never reopens a filled order.

### Reject by the market

`OrderRejectCmd` moves an UNACK or LIVE order to REJ, event `REJ`. `leavesQty` becomes 0 and earlier fills stay.
The reason goes to `rejectReason` and to a `VENUE_REJECT` notice; the client's `text` is never changed.

### Fills

A fill leaves the order LIVE while quantity is open, event `PARTIAL_FILL`. The fill that brings `leavesQty` to 0
moves LIVE → FILLED, event `FILL`. Two other changes can fill a LIVE order: a confirmed replace that lowers
`orderQty` to the executed quantity, and a correction that raises the executed quantity to `orderQty`.

### Bust that reopens a filled order

A bust, whack or correction that leaves quantity open moves FILLED → LIVE. Nothing else takes this transition.

### Expiry

`OrderExpireCmd` moves an UNACK or LIVE order to EXP, event `EXP`. `leavesQty` becomes 0 and `cumQty` stays. Every
order gets an `expireTime` from its time in force at creation, and the expiry poll of the OMS sends the command
when that time has passed. The venue is not asked first; it stops when it sees the published state. The reason is
kept as an `EXPIRY` notice.

### Close

`OrderCloseCmd` moves an order to CLOSED, event `CLOSE`. End of day closes finished orders. An operator can also
close a LIVE order, which sets its `leavesQty` to 0. The rules for expiry and end of day are on
[Order Expiry and Close](../../capabilities/order-expiry-and-close.md).

## 5. Cancelling an order: request and answer

A cancel has two steps, as in FIX. The request changes only `cancelState`; the venue's answer changes the state.

```mermaid
sequenceDiagram
    participant C as Client
    participant OMS as oms-core
    participant V as Venue
    C->>OMS: OrderCancelRequestCmd
    Note over OMS: cancelState PCXL, state stays LIVE<br/>event CXL_REQUEST
    OMS->>V: OrderMessage with cancelState PCXL
    alt open quantity cancelled
        V->>OMS: OrderCancelCmd
        Note over OMS: state CXL, cancelState CXL, leavesQty 0<br/>event CXL
    else too late, or unknown order
        V->>OMS: OrderCancelRejectCmd
        Note over OMS: cancelState REJ, state unchanged<br/>event CXL_REJ
    end
```

| Command | Allowed when | Effect |
|---|---|---|
| `OrderCancelRequestCmd` | LIVE, `leavesQty` above 0, no cancel pending | cancelState PCXL, `rejectReason` cleared |
| `OrderCancelCmd` | LIVE | state CXL, cancelState CXL, `leavesQty` 0, `cumQty` kept |
| `OrderCancelRejectCmd` | cancelState PCXL, or PMOD for a replace; order not CLOSED | cancelState REJ, reason and notice stored |

- **Unsolicited cancel.** `OrderCancelCmd` needs no request before it. The simulator uses it for an IOC
  (immediate or cancel) order that it cannot trade at once.
- **After a refused cancel** the client may ask again.
- **Before the acknowledgement** a cancel request for the market order itself is refused. A cancel of its client
  order does reach it: it stays UNACK with cancelState PCXL.
- **A cancel request for a client order** fans out: [Order Tree Handling](order-tree.md#cancelling-a-client-order).
- **Replace** works the same way with cancelState PMOD: [Order Replace](../../capabilities/order-replace.md).

## 6. State transition matrix

| From State | To State | Trigger | OMS command | FIX ExecType (150) | FIX OrdStatus (39) |
|-----------|----------|---------|---------|--------------|-----------|
| NEW | UNACK | Order accepted by the OMS | `OrderCreateCmd`, `OrderPlaceCmd` | A (Pending New) | A (Pending New) |
| UNACK | LIVE | Market acknowledges | `OrderAcceptCmd` | 0 (New) | 0 (New) |
| UNACK | REJ | Market rejects | `OrderRejectCmd` | 8 (Rejected) | 8 (Rejected) |
| UNACK | EXP | Time in force expired | `OrderExpireCmd` | C (Expired) | C (Expired) |
| LIVE | LIVE | Partial fill | `ExecutionCreateCmd` | F (Trade) | 1 (Partially filled) |
| LIVE | FILLED | Complete fill | `ExecutionCreateCmd` | F (Trade) | 2 (Filled) |
| LIVE | CXL | Canceled by the market, asked for or not | `OrderCancelCmd` | 4 (Canceled) | 4 (Canceled) |
| LIVE | REJ | Late reject | `OrderRejectCmd` | 8 (Rejected) | 8 (Rejected) |
| LIVE | EXP | Time in force expired | `OrderExpireCmd` | C (Expired) | C (Expired) |
| LIVE | CLOSED | Administrative close | `OrderCloseCmd` | none | none |
| FILLED | LIVE | Bust or correction that reopens quantity | `ExecutionBustCmd`, `ExecutionWhackCmd`, `ExecutionCorrectCmd` | H (Trade Cancel), G (Trade Correct) | 1 (Partially filled) or 0 (New) |
| FILLED | CLOSED | End of day | `OrderCloseCmd` | none | none |
| CXL | CLOSED | End of day | `OrderCloseCmd` | none | none |
| REJ | CLOSED | End of day | `OrderCloseCmd` | none | none |
| EXP | CLOSED | End of day | `OrderCloseCmd` | none | none |

The FIX columns say which message each step models. The OMS has no FIX session: commands and events carry the
meaning.

## 7. FIX messages for cancel and replace

| FIX message | OMS command or event |
|---|---|
| OrderCancelRequest (35=F) | `OrderCancelRequestCmd`, then cancelState PCXL (OrdStatus 6, Pending Cancel) |
| OrderCancelReplaceRequest (35=G) | `OrderReplaceRequestCmd`, then cancelState PMOD (OrdStatus E, Pending Replace) |
| ExecutionReport, ExecType 5 (Replaced) | `OrderReplaceCmd` |
| OrderCancelReject (35=9), CxlRejResponseTo 1 | `OrderCancelRejectCmd` while PCXL |
| OrderCancelReject (35=9), CxlRejResponseTo 2 | `OrderCancelRejectCmd` while PMOD |

The FIX reason codes OrdRejReason (103) and CxlRejReason (102) are not modelled; only the reason text is kept.

## 8. Example paths of an order

| Case | Path |
|---|---|
| Market order filled at once | NEW → UNACK → LIVE → FILLED |
| Limit order, 300 of 1,000 filled, then cancelled | NEW → UNACK → LIVE → CXL, `cumQty` 300, `leavesQty` 0 |
| IOC order with nothing to trade against | NEW → UNACK → LIVE → CXL, by an unsolicited cancel |
| Good-till-date order, partly filled at its expire time | NEW → UNACK → LIVE → EXP |
| Unknown symbol at the venue | NEW → UNACK → REJ |
| Trade broken after the last fill | LIVE → FILLED → LIVE |

How the quantities move in each step is on [Order Quantities](../model/order-quantities.md).

## 9. Edge cases: late, crossing and duplicate messages

What a venue reports happened, whether or not the OMS can apply it. A refused venue command that arrived over Kafka
is therefore kept on the dead-letter topic, and holds the later commands of the order tree until an operator acts
([Kafka Messaging](../../architecture/patterns/kafka-messaging.md)).

- **Late reject.** A venue may reject an order that it had acknowledged. LIVE → REJ is allowed for this.
- **Fill crosses a cancel.** Fills are accepted while a cancel is pending. If the cancel is applied first, a
  later fill is refused, because the order is not LIVE. The trade is real, so an operator has to book it.
- **Fill crosses an expiry.** The same: once the order is EXP, a fill is refused.
- **Fills overtake a replace.** Fills are accepted while a replace is pending. If they bring `cumQty` above
  `pendingOrderQty`, or fill the order, a confirmation of the replace is refused and kept for an operator.
- **Cancel request overtakes a replace.** A cancel request moves a market order from PMOD to PCXL. If the venue then
  confirms the replace, `OrderReplaceCmd` is refused, because it needs PMOD, and is kept for an operator. Found in
  the code, not tested.
- **Duplicate acknowledgement.** One with a known `commandId` is a duplicate and is dropped. One with a new
  `commandId` is refused, because the order is no longer UNACK, and is kept for an operator.
- **Fill before the acknowledgement.** The fill is refused and holds the tree, so the acknowledgement is held
  behind it. An operator redrives them: the fill, which is refused again and lines up behind the
  acknowledgement, then the acknowledgement, then the fill.

The steps are in the runbook in [Observability](../../infrastructure/observability.md).

## Related documents

[State Machine Framework](../../framework/state-machine.md),
[Task Orchestrator](../../framework/task-orchestrator.md),
[Order Event](../model/order-event.md),
[Exchange Simulator](../../architecture/context/exchange-simulator.md),
[Order Acceptance](../../capabilities/order-acceptance.md)
