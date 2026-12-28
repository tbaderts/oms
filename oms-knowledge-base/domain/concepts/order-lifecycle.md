---
aliases: [oms-concepts/order-lifecycle]
type: Specification
title: "Order Lifecycle Management Specification"
description: "Order states and transitions across the full lifecycle, combining state machine rules, business workflows and FIX semantics."
tags: [order-lifecycle, state-machine, fix]
status: draft
version: "1.0"
updated: "2026-12-28T20:20:00Z"
---
# Order Lifecycle Management Specification

> **Implementation status (reviewed 2026-12-28).** Built. The transitions on this page are those of
> `OrderStateMachineConfig.product()`, the state machine of a **market order**; `OrderLifecyclePageTest`
> in oms-core fails when they differ (SPEC-0183). A **client order** (`leg` CLI) has a machine of its
> own: see [Order State](../model/order-state.md#client-orders-spec-0022). The FIX messages, the
> conceptual event names (10.1) and the monitoring ideas (12) are design, not built. Capabilities:
> [Order Capture](../../capabilities/order-capture.md),
> [Order Acceptance](../../capabilities/order-acceptance.md),
> [Order Expiry and Close](../../capabilities/order-expiry-and-close.md).

**Author:** OMS Team

---

## 1. Overview

This specification provides a unified reference for order state transitions throughout the complete order lifecycle in the Order Management System (OMS). It consolidates state machine mechanics, business workflows, and FIX protocol semantics into a single authoritative document.

**Scope:** From order creation (NEW) to the finished states (FILLED, CXL, REJ, EXP) and the terminal state CLOSED. Finished orders are closed at end of day (SPEC-0029).

**Purpose:** Enable developers to understand and implement order lifecycle logic correctly by providing:
- Complete state diagram with all transitions
- Business triggers for each state change
- FIX protocol mappings
- Error paths and edge cases
- Example workflows

---

## 2. Order States

### 2.1 State Definitions

The `State` enum defines all possible order states:

```java
package org.omslab.common.model;

public enum State {
    NEW,      // Order created, not yet sent to market
    UNACK,    // Order sent to market, awaiting acknowledgment
    LIVE,     // Order active in market (acknowledged)
    FILLED,   // Order completely filled
    CXL,      // Order canceled
    REJ,      // Order rejected
    CLOSED,   // Order closed (administrative)
    EXP       // Order expired (GTD, IOC timeout)
}
```

### 2.2 State Categories

**Working States** (order can still be executed):
- `NEW` - Initial state
- `UNACK` - Pending market acknowledgment
- `LIVE` - Active in market

**Finished States** (nothing is open; closed at end of day):
- `FILLED` - Successful completion; a bust can still reopen it
- `CXL` - Canceled
- `REJ` - Rejected
- `EXP` - Expired

**Terminal State** (no further state change; a bust or correction can still change its quantities):
- `CLOSED` - Closed, by an operator or at end of day

---

## 3. Complete State Diagram

> **As built (SPEC-0029, SPEC-0022).** A processor asks `OrderStateMachines.forOrder(order)` for the
> order's state machine. The diagram shows the one of a market order
> (`OrderStateMachineConfig.product()`). Cancel-state rules are a configuration too
> (`CancelStateMachineConfig`, SPEC-0044).
>
> **Every change after creation goes through one pipeline (SPEC-0046).** Accept is a lifecycle action,
> `ACCEPT`, alongside reject, cancel, cancel request, cancel reject, expire and close. Each runs:
> load under a row lock → deduplicate by commandId → validate against the state machine → apply →
> save → record the event.
> - **ACCEPT** moves UNACK → LIVE, records `ACK` and stamps the market-ack SLA with the ingress
>   time. It is refused unless the order is UNACK, so an acknowledgement never takes
>   `FILLED → LIVE`, which is reserved for busts.
> - **Duplicates.** A repeated commandId answers 409 `urn:oms:error:duplicate-command`.
> - **Command log.** Every command is recorded in the [command log](../model/command-log.md).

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

    note right of NEW
        Initial state after
        order creation
    end note

    note right of UNACK
        Awaiting market
        acknowledgment
    end note

    note right of LIVE
        Active in market,
        available for execution
    end note

    note right of FILLED
        All quantity executed
        (cumQty = orderQty)
    end note
```

**Not transitions.** The state machine refuses these, though a reader who knows FIX may expect them:
- NEW → REJ: a create that fails validation is refused and nothing is stored (4.2).
- NEW → CXL and UNACK → CXL: an order can be canceled only once the market has acknowledged it (4.3).
- NEW → LIVE, NEW → FILLED and UNACK → FILLED: a fill needs a LIVE order, so the acknowledgement comes first (9.4).

---

## 4. State Transition Details

### 4.1 NEW → UNACK (Order Accepted by the OMS)

**Business Trigger:** Order passes validation and is released to the market. NEW is only the starting point
inside the create: the order is stored as UNACK.

**Conditions:**
- Order validation succeeds
- Risk checks pass
- Market connectivity available
- During market hours (if required)

**Actions:**
- Generate FIX NewOrderSingle (35=D) message
- Set `state = UNACK`
- Record `sendingTime`
- Update `placeQty` on parent order

**FIX Message:**
```
35=D|11=CLIENT123|55=AAPL|54=1|38=100|40=2|44=150.00|...
```

### 4.2 Refused Creates (No Transition)

**Business Trigger:** The order fails the order rules or a pre-trade limit, or repeats a `commandId`

A refused create stores nothing: no order row, no event, no state. Over REST the caller gets an error
with the reason (400 for a failed rule or limit); over Kafka the refusal is kept in the
[command log](../model/command-log.md). Section 5.3 shows the flow. A refusal by the venue is another
matter: that order exists and goes to REJ (4.5).

### 4.3 Cancel Before the Acknowledgement (No Transition)

**Business Trigger:** Client asks to cancel an order the market has not acknowledged yet

A cancel request for the market order itself needs a LIVE order with open quantity, so it is refused while
the order is UNACK. A cancel request for its client order reaches it all the same (SPEC-0023): the market
order stays UNACK with `cancelState = PCXL`. Either way it becomes CXL only after the acknowledgement,
because a cancel reported by the market needs a LIVE order.

### 4.4 UNACK → LIVE (Market Acknowledges)

**Business Trigger:** Market confirms order acceptance

**Conditions:**
- Market sends Execution Report with ExecType=NEW (150=0)
- Order validated by market

**Actions:**
- Set `state = LIVE`
- Order now available for execution
- Generate client acknowledgment

**FIX Message from Market:**
```
35=8|11=CLIENT123|150=0|39=0|...
```

### 4.5 UNACK → REJ (Market Rejects)

**Business Trigger:** Market rejects the order

**Conditions:**
- Unknown symbol at market
- Market-specific validation failure
- Order type not supported
- Price collar violation

**Actions:**
- Set `state = REJ`
- Forward rejection to client
- Record market rejection reason

**Implementation:** `OrderRejectCmd {orderId, text}` (REST `/api/command/execute` or the `commands`
topic), processed by `OrderLifecycleCommandProcessor`. Allowed from UNACK and LIVE. Sets
`leavesQty = 0`, stores the reason in `rejectReason` (the client's `text` is untouched), appends a
`VENUE_REJECT` / ERROR notice with the same text (SPEC-0094), records event `REJ`. Sent by the
[exchange simulator](../../architecture/context/exchange-simulator.md) for unknown symbols, invalid quantities, sub-penny limits and limits through the price
collar.

### 4.6 UNACK → EXP (Expired Before the Acknowledgement)

**Business Trigger:** The time in force runs out while the market has not answered

The same `OrderExpireCmd` and the same expiry poll as for a LIVE order; see 4.10.

**Actions:**
- Set `state = EXP`
- Set `leavesQty = 0`

### 4.7 LIVE → LIVE (Partial Fill)

**Business Trigger:** Execution received, quantity remaining

**Conditions:**
- Execution report received (150=F)
- `cumQty < orderQty` after execution

**Actions:**
- Update `cumQty` (add execution quantity)
- Update `leavesQty` (orderQty - cumQty)
- Recalculate `avgPx`
- Remain in LIVE state

**Example:**
```
Order: orderQty=1000, cumQty=0
Execution 1: lastQty=300 → cumQty=300, leavesQty=700 (LIVE)
Execution 2: lastQty=400 → cumQty=700, leavesQty=300 (LIVE)
```

### 4.8 LIVE → FILLED (Complete Fill)

**Business Trigger:** Final execution completes the order

**Conditions:**
- Execution report received
- `cumQty = orderQty` after execution

A confirmed replace that lowers `orderQty` to the executed quantity fills a LIVE order too (SPEC-0023), and so does a
correction that raises the executed quantity to `orderQty` (SPEC-0030).

**Actions:**
- Set `state = FILLED`
- Update `cumQty = orderQty`
- Set `leavesQty = 0`
- Finalize `avgPx`
- Generate fill notification to client

**FIX Message:**
```
35=8|11=CLIENT123|150=F|39=2|14=1000|151=0|6=150.25|...
```

### 4.9 LIVE → CXL (Cancel Accepted)

**Business Trigger:** Market accepts cancel request

**Conditions:**
- Cancel request sent (FIX 35=F)
- Market confirms cancellation (ExecType=4)
- No pending executions

**Actions:**
- Set `state = CXL`
- Set `leavesQty = 0`
- Preserve `cumQty` (partial fills remain)
- Generate cancel confirmation to client

**Implementation:** `OrderCancelCmd {orderId, text}`, processed by `OrderLifecycleCommandProcessor`.
Allowed from LIVE. Sets `state = CXL`, `cancelState = CXL`, `leavesQty = 0`, keeps `cumQty`,
records event `CXL`. Used both for a confirmed cancel request and for an unsolicited cancel by the
market (for example the unfilled remainder of an IOC order).

#### 4.9.1 Cancel Request Flow (FIX 35=F → ExecType=4 or 35=9)

A cancel request does not change `state`; it is tracked in `cancelState`, mirroring FIX
OrdStatus=6 (Pending Cancel):

```mermaid
sequenceDiagram
    participant C as Client
    participant OMS as oms-core
    participant V as Venue (exchange simulator)
    C->>OMS: OrderCancelRequestCmd
    Note over OMS: cancelState = PCXL, state stays LIVE<br/>event CXL_REQUEST
    OMS->>V: OrderMessage(cancelState=PCXL) on oms_orders
    alt open quantity at the venue
        V->>OMS: OrderCancelCmd
        Note over OMS: state = CXL, cancelState = CXL, leavesQty = 0<br/>event CXL
    else unknown order / nothing open
        V->>OMS: OrderCancelRejectCmd
        Note over OMS: cancelState = REJ, state stays LIVE<br/>event CXL_REJ
    end
```

| Command | Allowed when | Effect | Event |
|---|---|---|---|
| `OrderCancelRequestCmd` | state LIVE, leavesQty > 0, cancelState ≠ PCXL | cancelState → PCXL, rejectReason cleared | `CXL_REQUEST` |
| `OrderCancelCmd` | state LIVE | state → CXL, cancelState → CXL, leavesQty → 0 (its reason is kept only in the event log) | `CXL` |
| `OrderCancelRejectCmd` | cancelState = PCXL | cancelState → REJ, rejectReason ← reason, `CANCEL_REJECT` notice appended (a refused replace: `REPLACE_REJECT`; SPEC-0094) | `CXL_REJ` |

Fills are still accepted while a cancel is pending (§9.2): the venue cancels only what is still
open. Each precondition stops holding once its command has been applied, so a redelivered command
is refused and writes nothing (idempotency). After a cancel reject, the client may request again.

Preconditions alone do not cover a Kafka replay: after a cancel reject the order is LIVE again,
so a replayed cancel request would pass its precondition. Each lifecycle command therefore
carries a `commandId`, which the REST API requires (SPEC-0145). A command whose id already appears in the order's event log is
refused as `Duplicate command <id>` (`DeduplicateCommandTask`). The exchange simulator derives its
ids from the OMS event it answers, so its answers are replay-safe.

**Reference:** [Order Replace](order-replace.md) — Complete cancel/replace workflows

### 4.10 LIVE → EXP (Time-in-Force Expired)

> **As built (SPEC-0029, SPEC-0089, SPEC-0093).** `OrderExpireCmd` (ExecType=C) from LIVE or UNACK.
> Every order carries an `expireTime` computed from its time in force when it is created, and the
> OMS expires it when that passes, whatever the time in force, without a cancel to the venue; IOC
> remainders are cancelled by the venue (`OrderCancelCmd`). GOOD_TILL_CANCEL is not accepted; an
> open order without an `expireTime`, or an open GTC order from before, is expired by the next
> poll. The expiry's `text` says why, and the order keeps it as an `EXPIRY` / INFO notice
> (SPEC-0094, [Order](../model/order.md#notices-spec-0094)). See
> [Order Expiry and Close](../../capabilities/order-expiry-and-close.md).

**Business Trigger:** The order's `expireTime` passes, or the market reports ExecType=C

**Actions:**
- Set `state = EXP`
- Set `leavesQty = 0`
- Preserve `cumQty`

### 4.11 LIVE → CLOSED (Administrative Close)

> **As built (SPEC-0029).** `OrderCloseCmd` closes a LIVE order. CLOSED is final: the state does not
> change again, though a bust or correction still adjusts the quantities.

**Business Trigger:** Manual administrative action

**Conditions:**
- Operations team closes order
- System maintenance requiring order cleanup
- Stale order cleanup process

**Actions:**
- Set `state = CLOSED`
- Set `leavesQty = 0`
- Record reason in audit log

### 4.12 LIVE → REJ (Late Reject)

**Business Trigger:** Market rejects an order it had acknowledged

The same `OrderRejectCmd` as in 4.5. See 9.1.

### 4.13 FILLED → LIVE (Bust Reopens Quantity)

**Business Trigger:** A fill of a filled order is busted, so that quantity is open again (SPEC-0044, SPEC-0030)

Only a bust, a whack or a correction takes this transition. An acknowledgement never does: it needs an UNACK order.

### 4.14 FILLED, CXL, REJ, EXP → CLOSED (End of Day)

**Business Trigger:** End of day of the order's venue

End of day closes finished orders with `OrderCloseCmd`. Some wait for a later run, such as an order held behind a
dead letter. See
[Order Expiry and Close](../../capabilities/order-expiry-and-close.md).

---

## 5. Business Workflows

### 5.1 Market Order - Happy Path

```mermaid
sequenceDiagram
    participant Client
    participant OMS
    participant Market

    Client->>OMS: NewOrder (MARKET, 100 shares)
    OMS->>OMS: Validate (NEW)
    OMS->>Market: FIX NewOrderSingle
    OMS->>OMS: State = UNACK

    Market->>OMS: ExecutionReport (NEW)
    OMS->>OMS: State = LIVE
    OMS->>Client: Acknowledgment

    Market->>OMS: ExecutionReport (FILL, 100@50.00)
    OMS->>OMS: cumQty=100, State = FILLED
    OMS->>Client: Fill Confirmation
```

**States:** NEW → UNACK → LIVE → FILLED

### 5.2 Limit Order - Partial Fill Then Cancel

```mermaid
sequenceDiagram
    participant Client
    participant OMS
    participant Market

    Client->>OMS: NewOrder (LIMIT $50, 1000 shares)
    OMS->>Market: FIX NewOrderSingle
    OMS->>OMS: State = UNACK

    Market->>OMS: ExecutionReport (NEW)
    OMS->>OMS: State = LIVE

    Market->>OMS: ExecutionReport (PARTIAL, 300@50.00)
    OMS->>OMS: cumQty=300, leavesQty=700, State = LIVE

    Client->>OMS: CancelRequest
    OMS->>Market: FIX OrderCancelRequest

    Market->>OMS: ExecutionReport (CANCELED)
    OMS->>OMS: leavesQty=0, State = CXL
    OMS->>Client: Cancel Confirmation (300 filled, 700 canceled)
```

**States:** NEW → UNACK → LIVE → LIVE (partial) → CXL

**Reference:** [Order Quantity Calculations](order-quantity-calculations.md) — Quantity field semantics

### 5.3 Order Rejection - Pre-Trade Validation Failure

> **As built (SPEC-0102, SPEC-0103).** A create that fails validation or a pre-trade limit is
> refused before anything is stored: no order row, no event, no REJ state. The answer is HTTP 400
> with a `CommandResult` of status `FAILED` (on Kafka: `REFUSED` in the command log, acknowledged).
> The limits are per account: maximum order quantity, maximum order notional and maximum open
> exposure ([FR-057](../../capabilities/functional-requirements/FR-057-enforce-pre-trade-limits.md)).
> The diagram below shows that flow.

```mermaid
sequenceDiagram
    participant Client
    participant OMS

    Client->>OMS: OrderCreateCmd (ACC-1, AAPL, LIMIT 1001 @ 100)
    OMS->>OMS: Order rules (FR-002)
    OMS->>OMS: Pre-trade limits FAILED (max-order-qty)
    OMS->>Client: 400 FAILED "Account ACC-1: order quantity 1001 exceeds the maximum order quantity limit of 1000"
```

**States:** none (nothing is stored)

### 5.4 IOC Order - Fill or Cancel the Rest

An IOC order is filled or canceled only once it is LIVE. Like any order it can also be rejected, or expire, before that.

**Scenario A: Filled at once**
```
NEW → UNACK → LIVE → FILLED
```

**Scenario B: Nothing, or only a part, is filled**
```
NEW → UNACK → LIVE → CXL (the market cancels the rest with OrderCancelCmd)
```

### 5.5 GTD Order - Day End Expiration

> **As built (SPEC-0029, SPEC-0089).** The OMS does not send a cancel request at expiry: its expiry poll
> moves the order to EXP when `expireTime` passes and publishes it, and the venue (the simulator)
> stops working it on the published final state. With a real venue, a fill crossing that expiry
> would be refused; see the known gaps in [Order Expiry and Close](../../capabilities/order-expiry-and-close.md).

```mermaid
sequenceDiagram
    participant OMS
    participant Market
    participant Scheduler

    OMS->>Market: NewOrder (GTD, expireTime=4:00pm)
    Market->>OMS: Acknowledged (LIVE)

    Note over OMS: Order works in market all day

    Market->>OMS: Partial Fill (cumQty=500)
    OMS->>OMS: State = LIVE

    Scheduler->>OMS: expireTime passed (expiry poll)
    OMS->>OMS: leavesQty=0, State = EXP
    OMS->>Market: Final state published, stop working the order
```

**States:** NEW → UNACK → LIVE → LIVE (partial) → EXP

---

## 6. State Transition Matrix

| From State | To State | Trigger | FIX ExecType | OrdStatus |
|-----------|----------|---------|--------------|-----------|
| NEW | UNACK | Order accepted by the OMS | N/A | A (Pending New) |
| UNACK | LIVE | Market acknowledges | 0 (New) | 0 (New) |
| UNACK | REJ | Market rejects | 8 (Rejected) | 8 (Rejected) |
| UNACK | EXP | Time in force expired | C (Expired) | C (Expired) |
| LIVE | LIVE | Partial fill | F (Trade) | 1 (Partial) |
| LIVE | FILLED | Complete fill | F (Trade) | 2 (Filled) |
| LIVE | CXL | Canceled by the market, asked for or not | 4 (Canceled) | 4 (Canceled) |
| LIVE | REJ | Late reject | 8 (Rejected) | 8 (Rejected) |
| LIVE | EXP | Time in force expired | C (Expired) | C (Expired) |
| LIVE | CLOSED | Administrative close | N/A | N/A |
| FILLED | LIVE | Bust that reopens quantity (SPEC-0044, SPEC-0030) | H (Trade Cancel) | 1 (Partial) |
| FILLED | CLOSED | End of day | N/A | N/A |
| CXL | CLOSED | End of day | N/A | N/A |
| REJ | CLOSED | End of day | N/A | N/A |
| EXP | CLOSED | End of day | N/A | N/A |

**Reference:** [State Machine Framework](../../framework/state-machine.md) — Generic state machine implementation

---

## 7. FIX Protocol Integration

### 7.1 ExecType Values (FIX Tag 150)

| Code | Name | OMS State Transition |
|------|------|---------------------|
| 0 | New | UNACK → LIVE |
| 4 | Canceled | → CXL |
| 8 | Rejected | → REJ |
| C | Expired | → EXP |
| F | Trade (Fill) | → LIVE (partial) or FILLED (complete) |

### 7.2 OrdStatus Values (FIX Tag 39)

| Code | Name | OMS State Mapping |
|------|------|-------------------|
| 0 | New | LIVE |
| 1 | Partially filled | LIVE (with cumQty > 0) |
| 2 | Filled | FILLED |
| 4 | Canceled | CXL |
| 8 | Rejected | REJ |
| A | Pending New | UNACK |
| C | Expired | EXP |

---

## 8. Quantity Field Relationships

### 8.1 Field Semantics by State

| State | orderQty | cumQty | leavesQty | Invariant |
|-------|----------|--------|-----------|-----------|
| NEW | Set | 0 | orderQty | leavesQty = orderQty - cumQty |
| UNACK | Set | 0 | orderQty | leavesQty = orderQty - cumQty |
| LIVE | Set | 0 to < orderQty | > 0 | leavesQty = orderQty - cumQty |
| LIVE (partial) | Set | > 0, < orderQty | > 0 | leavesQty = orderQty - cumQty |
| FILLED | Set | orderQty | 0 | cumQty = orderQty |
| CXL | Set | 0 to < orderQty | 0 | leavesQty forced to 0 |
| EXP | Set | 0 to < orderQty | 0 | leavesQty forced to 0 |
| REJ | Set | 0 to < orderQty | 0 | leavesQty forced to 0; fills before a late reject remain |
| CLOSED | Set | 0 to orderQty | 0 | leavesQty forced to 0 |

**Key Invariant:** `leavesQty = orderQty - cumQty` (except when forced to 0 in a finished or closed order)

**Reference:** [Order Quantity Calculations](order-quantity-calculations.md)

---

## 9. Error Paths and Edge Cases

### 9.1 Late Rejection

**Scenario:** Market accepts order (LIVE) but later rejects due to compliance issue.

**Path:** NEW → UNACK → LIVE → REJ

**Handling:** Rare but possible. System must handle late state transition to REJ even from LIVE.

### 9.2 Cancel While Filling

**Scenario:** Cancel request sent while execution is in-flight.

**Possible Outcomes:**
1. **Cancel accepted first:** Order goes to CXL, and the execution is refused because the order is not LIVE. Over
   Kafka it is kept on the dead-letter topic (SPEC-0135): the trade is real, so an operator books it
   and releases the hold it has on the order (SPEC-0149)
2. **Cancel rejected (Too late):** Execution processed, cancel request rejected
3. **Partial fill then cancel:** Execution processed first, then cancel accepted

**Handling:** Use event sequencing and idempotency keys to ensure correct final state.

### 9.3 Duplicate Acknowledgments

**Scenario:** Market sends duplicate NEW acknowledgment.

**Handling:** An acknowledgement needs an UNACK order, so the second one is refused and changes nothing.
- One that repeats a `commandId` is answered as a duplicate; over Kafka it is acknowledged.
- One with a new `commandId` is a venue fact the rules refuse: over Kafka it is kept on the dead-letter topic for
  an operator (SPEC-0135), and holds the later commands of the order, its fills included (SPEC-0149). A redrive is
  refused again, so the operator releases the hold; see the runbook in
  [Observability](../../infrastructure/observability.md).

### 9.4 Fill Without Acknowledgment

**Scenario:** Execution received before NEW acknowledgment (race condition).

**Handling:** The fill is refused: a fill needs a LIVE order. Over Kafka it is kept on the dead-letter topic
(SPEC-0135) and holds the later commands of the order, the acknowledgement included (SPEC-0149). An operator
redrives them: the fill first, which is refused again and lines up behind the acknowledgement; then the
acknowledgement; then the fill's new dead letter. The runbook is in
[Observability](../../infrastructure/observability.md).

---

## 10. State Persistence and Event Sourcing

### 10.1 Event Types

| State Transition | Event Type | Example |
|-----------------|------------|---------|
| NEW | OrderCreatedEvent | `{ orderId, orderQty, symbol, price }` |
| → UNACK | OrderSentEvent | `{ orderId, sendingTime, exDestination }` |
| → LIVE | OrderAcknowledgedEvent | `{ orderId, execID }` |
| → LIVE (fill) | ExecutionReceivedEvent | `{ orderId, execID, lastQty, lastPx, cumQty }` |
| → FILLED | OrderFilledEvent | `{ orderId, cumQty, avgPx }` |
| → CXL | OrderCanceledEvent | `{ orderId, canceledQty, reason }` |
| → REJ | OrderRejectedEvent | `{ orderId, reason, rejectCode }` |
| → EXP | OrderExpiredEvent | `{ orderId, reason }` |

The table above is the conceptual model. In oms-core, each change appends one row to
`order_events` with an `Event` value (`oms-core/src/main/java/org/omslab/core/model/Event.java`), the triggering command, the
resulting state and a snapshot:

| `Event` | Recorded by | Change |
|---|---|---|
| `NEW_ORDER` | `OrderCreateCmd` | NEW → UNACK |
| `ACK` | `OrderAcceptCmd` | UNACK → LIVE |
| `PARTIAL_FILL` / `FILL` | `ExecutionCreateCmd` | quantities; LIVE → FILLED on the last fill |
| `REJ` | `OrderRejectCmd` | UNACK/LIVE → REJ |
| `CXL` | `OrderCancelCmd` | LIVE → CXL |
| `CXL_REQUEST` | `OrderCancelRequestCmd` | cancelState → PCXL |
| `CXL_REJ` | `OrderCancelRejectCmd` | cancelState PCXL → REJ |
| `EXP` | `OrderExpireCmd` | UNACK/LIVE → EXP |
| `CLOSE` | `OrderCloseCmd` | → CLOSED |
| `EXEC_BUST` | a bust (processed from SPEC-0030) | quantities reduced, FILLED → LIVE when quantity reopens; the execution becomes BUSTED |
| `EXEC_CORRECT` | a correction (processed from SPEC-0030) | quantities as corrected; the execution becomes CORRECTED |
| `EXEC_WHACK` | a manual cancel (processed from SPEC-0030) | as a bust; the execution becomes BUSTED |

An event about one execution, whether a fill, bust, correction or whack, names it in
`order_events.exec_id` (SPEC-0044). Its history is therefore
`GET /api/query/orders/{orderId}/events?execId=…`.

**Reference:** [OMS State Store](../../architecture/concepts/state-store.md) — Event sourcing patterns

---

## 11. Testing State Transitions

### 11.1 Unit Test Pattern

A test asks the state machine; it never sets a state by hand (`OrderStateMachineConfigTest` pins them all):

```java
private final StateMachineConfig<State> machine = OrderStateMachineConfig.product();

@Test
void aFillNeedsTheAcknowledgementFirst() {
    assertTrue(machine.isValidTransition(State.UNACK, State.LIVE));
    assertTrue(machine.isValidTransition(State.LIVE, State.FILLED));
    assertFalse(machine.isValidTransition(State.UNACK, State.FILLED));
}
```

### 11.2 Integration Test Scenarios

- Market order filled at once (NEW → UNACK → LIVE → FILLED)
- Limit order partial fill then complete (NEW → UNACK → LIVE → LIVE → FILLED)
- Create refused by validation (nothing stored)
- Order rejected by the market (NEW → UNACK → REJ)
- Cancel request for a market order before the acknowledgement (refused, the order stays UNACK)
- Cancel request for a client order whose market order is UNACK (UNACK with cancelState PCXL)
- Cancel after acknowledgment (LIVE → CXL)
- Expiry of an acknowledged order (LIVE → EXP)
- Expiry before the acknowledgement (UNACK → EXP)
- IOC order not filled (NEW → UNACK → LIVE → CXL)
- Bust of a filled order (FILLED → LIVE)
- End of day (FILLED → CLOSED, CXL → CLOSED, REJ → CLOSED, EXP → CLOSED)

---

## 12. Monitoring and Alerts

### 12.1 Key Metrics

| Metric | Description | Alert Threshold |
|--------|-------------|-----------------|
| `orders_in_unack` | Orders stuck in UNACK | > 100 for > 5 minutes |
| `unack_to_live_duration_p99` | Time to market acknowledgment | > 2 seconds |
| `live_to_filled_duration_p99` | Time from live to filled | > 30 seconds (for market orders) |
| `rejection_rate` | % of orders rejected | > 5% |
| `cancel_accept_rate` | % of cancel requests accepted | < 95% |

### 12.2 Dashboard Views

- **Order State Distribution** - Pie chart of orders by current state
- **State Transition Timeline** - Time-series of state changes
- **Stuck Orders** - Orders in UNACK > threshold
- **Rejection Reasons** - Top rejection reasons by count

---

## 13. Related Documents

- [State Machine Framework](../../framework/state-machine.md) — Generic state machine implementation and configuration
- [Order Replace](order-replace.md) — Complete cancel/replace workflows and FIX semantics
- [Domain Model](../model/domain-model.md) — Order entity field definitions and State enum
- [Order Quantity Calculations](order-quantity-calculations.md) — Quantity field calculations (cumQty, leavesQty)
- [Task Orchestration Framework](../../framework/task-orchestrator.md) — StateTransitionTask usage in pipelines
- [OMS State Store](../../architecture/concepts/state-store.md) — Event sourcing for state transitions
- [Exchange Simulator](../../architecture/context/exchange-simulator.md) — Simulated venue that drives ack, fill, reject and cancel flows

---

**Document Status:** This is a living document. Update when new states or transitions are added to the system.
