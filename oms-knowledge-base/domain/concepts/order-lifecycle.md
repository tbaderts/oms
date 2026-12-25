---
aliases: [oms-concepts/order-lifecycle]
type: Specification
title: "Order Lifecycle Management Specification"
description: "Order states and transitions across the full lifecycle, combining state machine rules, business workflows and FIX semantics."
tags: [order-lifecycle, state-machine, fix]
status: draft
version: "1.0"
updated: "2026-12-25T10:30:00Z"
---
# Order Lifecycle Management Specification

> **Implementation status (reviewed 2026-11-14).** Built, with differences. The transitions in force are on
> [Order State](../model/order-state.md), checked by `OrderStateMachineConfig`. Where this document
> differs, the code wins: there is no NEW → REJ or NEW → CXL (an invalid create is refused with
> `400` and no order is stored), and no UNACK → FILLED (a fill needs a LIVE order). The code adds
> FILLED → LIVE (a bust that reopens quantity, SPEC-0044) and moves every finished order to CLOSED
> at end of day. Capabilities: [Order Capture](../../capabilities/order-capture.md),
> [Order Acceptance](../../capabilities/order-acceptance.md),
> [Order Expiry and Close](../../capabilities/order-expiry-and-close.md).

**Author:** OMS Team

---

## 1. Overview

This specification provides a unified reference for order state transitions throughout the complete order lifecycle in the Order Management System (OMS). It consolidates state machine mechanics, business workflows, and FIX protocol semantics into a single authoritative document.

**Scope:** From order creation (NEW) to the finished states (FILLED, CXL, REJ, EXP) and the terminal state CLOSED. As built, only CLOSED is terminal: finished orders are closed at end of day (SPEC-0029).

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
package org.example.common.model;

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

**Terminal States** (order lifecycle complete):
- `FILLED` - Successful completion
- `CXL` - Canceled
- `REJ` - Rejected
- `CLOSED` - Administratively closed
- `EXP` - Expired

---

## 3. Complete State Diagram

> **As built (SPEC-0029).** The OMS runs one product state machine (`OrderStateMachineConfig.product()`,
> obtained through `OrderStateMachines.forOrder(order)`):
> NEW→UNACK; UNACK→LIVE, REJ, EXP; LIVE→FILLED, CXL, REJ, EXP, CLOSED; FILLED→LIVE (a bust that
> reopens quantity, SPEC-0044); FILLED, CXL, REJ, EXP→CLOSED. CLOSED is the only terminal state.
> Cancel-state rules are a configuration too (`CancelStateMachineConfig`, SPEC-0044). The diagram
> below is the full specification; see
> [Order State](../model/order-state.md) for the differences.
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

    NEW --> UNACK: Send to Market
    NEW --> REJ: Validation Failed
    NEW --> CXL: Cancel Before Send

    UNACK --> LIVE: Market Acknowledges
    UNACK --> REJ: Market Rejects
    UNACK --> CXL: Cancel Accepted
    UNACK --> FILLED: Immediate Fill (IOC)

    LIVE --> LIVE: Partial Fill
    LIVE --> FILLED: Complete Fill
    LIVE --> CXL: Cancel Accepted
    LIVE --> REJ: Late Reject
    LIVE --> EXP: Time-in-Force Expired
    LIVE --> CLOSED: Administrative Close

    FILLED --> [*]
    CXL --> [*]
    REJ --> [*]
    CLOSED --> [*]
    EXP --> [*]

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

---

## 4. State Transition Details

### 4.1 NEW → UNACK (Send to Market)

**Business Trigger:** Order passes validation and is routed to market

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

### 4.2 NEW → REJ (Validation Failed)

**Business Trigger:** Order fails pre-trade validation

**Conditions:**
- Invalid symbol
- Price out of bounds (limit up/down)
- Insufficient buying power
- Position limit exceeded
- Duplicate `clOrdId`

**Actions:**
- Set `state = REJ`
- Generate rejection message to client
- No order is created: the command is refused with HTTP 400 and the reason is in the response
  (the client's `text` is never used for reasons; venue refusals go to `rejectReason`, §4.5)

**FIX Message to Client:**
```
35=8|11=CLIENT123|150=8|39=8|58=Invalid symbol|...
```

### 4.3 NEW → CXL (Cancel Before Send)

**Business Trigger:** Client cancels order before market routing

**Conditions:**
- Order still in NEW state
- Cancel request received (FIX OrderCancelRequest 35=F)

**Actions:**
- Set `state = CXL`
- Set `leavesQty = 0`
- Preserve `cumQty` (should be 0)
- No market communication needed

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

### 4.6 UNACK → FILLED (Immediate Fill)

**Business Trigger:** IOC order fills immediately

**Conditions:**
- TimeInForce = IOC (Immediate or Cancel)
- Market matches immediately
- Full quantity available

**Actions:**
- Set `state = FILLED`
- Update `cumQty = orderQty`
- Set `leavesQty = 0`
- Calculate `avgPx`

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

**Business Trigger:** Order expires per time-in-force rules

**Conditions:**
- TimeInForce = GTD and `expireTime` reached
- TimeInForce = DAY and market close reached
- TimeInForce = IOC and not immediately filled

**Actions:**
- Set `state = EXP`
- Set `leavesQty = 0`
- Preserve `cumQty`
- Generate expiration notice to client

### 4.11 LIVE → CLOSED (Administrative Close)

> **As built (SPEC-0029).** `OrderCloseCmd` closes a LIVE order, and end of day closes every finished
> order (FILLED, CXL, REJ, EXP). CLOSED means nothing more happens to the order.

**Business Trigger:** Manual administrative action

**Conditions:**
- Operations team closes order
- System maintenance requiring order cleanup
- Stale order cleanup process

**Actions:**
- Set `state = CLOSED`
- Set `leavesQty = 0`
- Record reason in audit log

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
> The diagram below shows that flow; the FIX-style "State = REJ" of the original design is not built.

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

### 5.4 IOC Order - Immediate Fill or Expire

**Scenario A: Immediate Fill**
```
NEW → UNACK → FILLED (market matches immediately)
```

**Scenario B: No Match**
```
NEW → UNACK → EXP (no liquidity, order expires)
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

    Scheduler->>OMS: 4:00pm Reached
    OMS->>Market: CancelRequest
    Market->>OMS: Canceled
    OMS->>OMS: State = EXP
```

**States:** NEW → UNACK → LIVE → LIVE (partial) → EXP

---

## 6. State Transition Matrix

| From State | To State | Trigger | FIX ExecType | OrdStatus |
|-----------|----------|---------|--------------|-----------|
| NEW | UNACK | Send to market | N/A | A (Pending New) |
| NEW | REJ | Validation failed | 8 (Rejected) | 8 (Rejected) |
| NEW | CXL | Cancel before send | 4 (Canceled) | 4 (Canceled) |
| UNACK | LIVE | Market acknowledges | 0 (New) | 0 (New) |
| UNACK | REJ | Market rejects | 8 (Rejected) | 8 (Rejected) |
| UNACK | CXL | Cancel accepted | 4 (Canceled) | 4 (Canceled) |
| UNACK | FILLED | Immediate fill (IOC) | F (Trade) | 2 (Filled) |
| LIVE | LIVE | Partial fill | F (Trade) | 1 (Partial) |
| LIVE | FILLED | Complete fill | F (Trade) | 2 (Filled) |
| LIVE | CXL | Cancel accepted | 4 (Canceled) | 4 (Canceled) |
| LIVE | EXP | TIF expired | C (Expired) | C (Expired) |
| FILLED | LIVE | Bust that reopens quantity (SPEC-0044; processed from SPEC-0030) | H (Trade Cancel) | 1 (Partial) |
| LIVE | CLOSED | Admin close | N/A | N/A |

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
| REJ | Set | 0 | 0 | No executions |

**Key Invariant:** `leavesQty = orderQty - cumQty` (except when forced to 0 in terminal states)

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
1. **Cancel accepted:** Order goes to CXL, execution ignored
2. **Cancel rejected (Too late):** Execution processed, cancel request rejected
3. **Partial fill then cancel:** Execution processed first, then cancel accepted

**Handling:** Use event sequencing and idempotency keys to ensure correct final state.

### 9.3 Duplicate Acknowledgments

**Scenario:** Market sends duplicate NEW acknowledgment.

**Handling:**
- Check if already in LIVE state
- Ignore duplicate if state unchanged
- Log warning for audit

### 9.4 Fill Without Acknowledgment

**Scenario:** Execution received before NEW acknowledgment (race condition).

**Handling:**
- Process execution
- Transition directly NEW → LIVE or NEW → FILLED
- Skip UNACK state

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
`order_events` with an `Event` value (`oms-core/src/main/java/org/example/oms/model/Event.java`), the triggering command, the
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

```java
@Test
void testOrderLifecycle_HappyPath() {
    // Create order
    Order order = Order.builder()
        .orderId("ORD123")
        .orderQty(BigDecimal.valueOf(1000))
        .state(State.NEW)
        .cumQty(BigDecimal.ZERO)
        .leavesQty(BigDecimal.valueOf(1000))
        .build();

    // Transition to UNACK
    order.setState(State.UNACK);
    assertEquals(State.UNACK, order.getState());

    // Transition to LIVE
    order.setState(State.LIVE);
    assertEquals(State.LIVE, order.getState());

    // Partial fill
    order.setCumQty(BigDecimal.valueOf(300));
    assertEquals(BigDecimal.valueOf(700),
        order.getOrderQty().subtract(order.getCumQty()));

    // Complete fill
    order.setCumQty(order.getOrderQty());
    order.setState(State.FILLED);
    assertEquals(State.FILLED, order.getState());
    assertEquals(BigDecimal.ZERO,
        order.getOrderQty().subtract(order.getCumQty()));
}
```

### 11.2 Integration Test Scenarios

- [ ] Market order immediate fill (NEW → UNACK → FILLED)
- [ ] Limit order partial fill then complete (NEW → UNACK → LIVE → LIVE → FILLED)
- [ ] Order rejection at validation (NEW → REJ)
- [ ] Order rejection at market (NEW → UNACK → REJ)
- [ ] Cancel before market send (NEW → CXL)
- [ ] Cancel after acknowledgment (LIVE → CXL)
- [ ] GTD expiration (LIVE → EXP)
- [ ] IOC expiration (UNACK → EXP)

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
