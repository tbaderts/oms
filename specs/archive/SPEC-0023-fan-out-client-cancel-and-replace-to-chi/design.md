# Design — SPEC-0023: Fan out client cancel and replace to children

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

Built by SPEC-0022 (oms-core `org.example.oms.service`), on which this design builds:

- **`TreeLock`** locks a tree's root row before any member. `LoadOrderTask` (lifecycle) and the fill
  and placement pipelines use it. The context holds `TreeLock.ROOT` (locked root) and
  `TreeLock.ORIGINAL` (a detached copy of the member before the command).
- **`OrderLifecyclePipeline`:** `LoadOrderTask` (50), `DeduplicateCommandTask` (75),
  `CheckExpectedVersionTask` (80), `ValidateLifecycleActionTask` (100), `ApplyLifecycleActionTask`
  (300), `SaveOrderTask` (400), `PublishOrderEventTask` (500), `RippleToParentTask` (1000).
  - `LifecycleAction` is an enum of (target state, resulting cancelState, event, closes open
    quantity, reason effect): ACCEPT, REJECT, CANCEL, CANCEL_REQUEST, CANCEL_REJECT, EXPIRE, CLOSE,
    CANCEL_CLIENT.
  - `ValidateLifecycleActionTask` refuses venue actions on a `CLI` order. It turns a cancel request
    on a `CLI` order without open children into CANCEL_CLIENT, and refuses one with open children
    (`OrderRepository.existsOpenChild`), the gap this ticket closes.
- **`RippleToParentTask`** applies `ParentEffects.of(childEvent, childBefore, lastQty)` to the client
  order and appends the client's event with `Cause(child, childVersion)`.
  - Effects today: fill → `cumQty`/`leavesQty`/`avgPx`/FILLED; REJ, CXL, EXP → `placeQty` −= open
    quantity.
  - A finished client (CXL, EXP, CLOSED) keeps `leavesQty` 0 (SPEC-0022 D13).
- **The cancel-state machine** (`CancelStateMachineConfig`, nodes NONE, PCXL, PMOD, REJ, CXL):
  NONE→PCXL/CXL; PCXL→REJ/CXL; REJ→PCXL; CXL→PCXL; PMOD→PCXL. PMOD is never entered.
- **The appender.** `OrderEventAppender.appendOrderEvent(order, event, command[, cause])` writes the
  event with `command_id = command.commandId`. `order_events` is unique on `(order_id, command_id)`
  (through `order_event_keys`), so **an order can record only one event per command id**.
- **The venue protocol.** A market order is published (outbox → `oms_orders`) with its new
  cancelState. On a change into PCXL the simulator (`ExchangeEngine.cancelRequest`) answers
  `OrderCancelCmd` while open, else `OrderCancelRejectCmd` "Too late to cancel". `SimOrder` tracks
  `cumQty`, `leavesQty` and `done`. `CommandSink` has accept, fill, reject, cancel and
  cancelReject.
- **Orders** have no pending values. Replace has no command, schema or handler.

**Knowledge-base specs read:**
- `domain/concepts/order-replace.md` §4 (replace workflow, pending values) and §5 (cancel
  propagation, partial cancel);
- `order-quantity-calculations.md` §7.4;
- architecture review §6 ("Downward propagation, tracked per child").

**Closest examples followed:**
- SPEC-0022's ripple, for the upward answers;
- `CANCEL_CLIENT`, for client-only lifecycle actions;
- `ExchangeEngine.cancelRequest`, for the simulator's replace.

## Approach

```mermaid
sequenceDiagram
  participant D as Desk / client
  participant C as client order C (CLI)
  participant M as market orders Mi (MKT)
  participant V as venue (simulator)
  D->>C: OrderCancelRequestCmd / OrderReplaceRequestCmd (price)
  Note over C,M: one transaction, root lock: C PCXL|PMOD, each open Mi PCXL|PMOD (cause = C's event)
  M-->>V: OrderMessage with PCXL|PMOD (+ pending values)
  V->>M: OrderCancelCmd / OrderReplaceCmd / OrderCancelRejectCmd
  Note over M,C: per answer, one transaction: Mi's event, ripple to C (CHILD_*), and on the last answer C's resolution
```

### 1. Cancel fan-out

- **`ValidateLifecycleActionTask`, CANCEL_REQUEST on a `CLI` order:**
  - **No open child:** CANCEL_CLIENT, as before.
  - **Open children,** with C LIVE and its cancelState NONE, REJ or CXL (never PCXL or PMOD): allowed
    as CANCEL_REQUEST. The context flag `FanOut.KEY` marks it for fan-out.
  - **C already PCXL or PMOD:** refused, "a cancel or replace is already pending on client order …"
    (AC-5).
  - **An open child with its own cancel or replace pending** (a desk request on a market order):
    refused, "market order M is awaiting the venue's answer to a cancel or replace" (D9). So the
    fan-out asks every open child, and the children the resolver waits for are exactly those asked.
- **New `org.example.oms.service.tree.FanOutToChildrenTask`** (`ConditionalTask`, order 600, after
  C's event is appended, so the cause version is known). It runs when the context has `FanOut.KEY`.
  1. Loads C's open children: `OrderRepository.findOpenChildren(parentOrderId)`, state NEW, UNACK or
     LIVE with `leavesQty` > 0 and cancelState not PCXL or PMOD, ordered by id. They are protected by
     the root lock already held, so no row lock is needed, and `txNr` stays the safety net.
  2. For each child: cancelState PCXL, `rejectReason` cleared, `transactTime` now; save.
  3. Appends `appendOrderEvent(child, CXL_REQUEST, command, new Cause(C, cVersion))`.
  4. The appender's outbox row publishes the child with PCXL: that is the venue cancel request.

  Each child's event uses the command's id under its own `(order_id, command_id)` key, so there is no
  collision.
- **The answers ripple through `RippleToParentTask`**, extended by §3:
  - `CXL` → `CHILD_CXL`, as SPEC-0022;
  - **new:** `CXL_REJ` → `CHILD_CXL_REJ`, with no quantity change.

### 2. Replace

**Contracts.** `OrderReplaceRequestCmd(orderId, orderQty?, price?)` and `OrderReplaceCmd(orderId,
text?)`; see Contract Changes.

**Dispatch.** Both are lifecycle commands: `OrderLifecycleCommandProcessor.supports` and `process`
map them to new actions, and the request's values go into the context (`ReplaceValues.KEY`:
`orderQty`, `price`).

**New `LifecycleAction`s:**
- **REPLACE_REQUEST** `(null, PMOD, Event.REPLACE_REQUEST, false, CLEAR)`: sets pending values.
- **REPLACE** `(null, null, Event.REPLACE, false, NONE)`: applies the pending values. The venue's
  `OrderReplaceCmd` becomes this.
- **REPLACE_CLIENT** `(null, null, Event.REPLACE, false, NONE)`: applies the request's values at
  once, on a `CLI` order whose change needs no venue.
- **CANCEL_REJECT on an order in PMOD** becomes **REPLACE_REJECT** `(null, REJ, Event.REPLACE_REJ,
  false, SET)`: clears the pending values, and the order keeps its values. This is FIX
  OrderCancelReject with CxlRejResponseTo 2, so the venue uses the existing command.

**`ValidateLifecycleActionTask`, for REPLACE_REQUEST.**
- **Every order:**
  - state LIVE (UNACK too, for a market order the venue hasn't acknowledged), and cancelState not PCXL
    or PMOD;
  - at least one of `orderQty`/`price`, each different from the current value;
  - `orderQty` ≥ `cumQty` and > 0;
  - `price` positive, and given only for a priced order type: refused for MARKET, STOP and
    MARKET_ON_CLOSE (D13).
- **`CLI`:**
  - **`orderQty` given and < `placeQty` + `pendingIncreases(C)`:** refused, "below the placed quantity
    P (including pending increases); reduce or cancel market orders first" (D10).
  - **Quantity only, or price without open children:** becomes REPLACE_CLIENT.
  - **Price with open children:** stays REPLACE_REQUEST with `FanOut.KEY`, and only the price is
    pending on C. Refused while an open child has its own request pending (D9).
  - **Quantity and price together:** the quantity applies at once in the same transaction (it must
    satisfy the `placeQty` rule above), and the price fans out.
- **`MKT` placed from a `CLI` order:** an `orderQty` increase must fit the client's unplaced quantity,
  `client.orderQty − client.placeQty − pendingIncreases(client)`. Otherwise it is refused.
  - `pendingIncreases` = Σ over C's children in PMOD of max(`pendingOrderQty` − `orderQty`, 0),
    queried under the root lock (`OrderRepository.sumPendingIncreases`).
  - `ValidatePlacementTask` (SPEC-0022) subtracts it too, so a pending increase and a placement can't
    both take the same unplaced quantity.
- **REPLACE** (venue confirm) requires cancelState PMOD and pending values. **CANCEL_REJECT** on PMOD
  becomes REPLACE_REJECT. Venue-side REPLACE and REPLACE_REJECT on a `CLI` order are refused, as the
  other venue actions are.

**`ApplyLifecycleActionTask`:**
- **REPLACE_REQUEST:** cancelState PMOD, `pendingOrderQty`/`pendingPrice` from `ReplaceValues`.
- **REPLACE:** `orderQty` = `pendingOrderQty` ?: `orderQty`, `price` = `pendingPrice` ?: `price`,
  `leavesQty` = `orderQty − cumQty`, pending values cleared, cancelState null. If `leavesQty` is 0 and
  the order is LIVE, it goes FILLED through the machine (a replace down to the filled quantity).
- **REPLACE_CLIENT:** the same, from the request's values directly.
- **REPLACE_REJECT:** pending values cleared, cancelState REJ, `rejectReason` set.

**Fan-out of a client price replace.** `FanOutToChildrenTask`, with `FanOut.KEY` and action
REPLACE_REQUEST, sets each open child to PMOD with `pendingPrice` and appends `REPLACE_REQUEST`
caused by C's event, exactly as for cancel.

**Cancel-state machine (P-10)** gains NONE→PMOD, REJ→PMOD, PMOD→REJ, PMOD→NONE (replaced). PMOD→PCXL
stays for market orders. For `CLI` orders the validation refuses any request while PCXL or PMOD.

### 3. Ripple of answers and resolution: `RippleToParentTask` and `ParentEffects`

**`ParentEffects.of(childEvent, childBefore, childAfter, lastQty)`** gains `childAfter`, and these
rows:

| Child event | Parent effect | Parent event |
|---|---|---|
| `CXL_REJ` | none on quantities | `CHILD_CXL_REJ` |
| `REPLACE` | `placeQty` += `childAfter.orderQty − childBefore.orderQty` | `CHILD_REPLACE` |
| `REPLACE_REJ` | none on quantities | `CHILD_REPLACE_REJ` |
| `CXL_REQUEST`, `REPLACE_REQUEST` | none: these come down from the client, not up | none |

Existing rows are unchanged.

**Resolution.** After applying the effect, or when the child event has no parent effect but C's
cancelState is PCXL or PMOD (D11), the task asks `PendingRequestResolver.resolve(client,
cause)`, a new class in `service.tree`. It acts only when C's cancelState is PCXL or PMOD and none of
C's children is still pending (state NEW, UNACK or LIVE and cancelState equal to C's: PCXL for a
cancel, PMOD for a replace). Then:
- **Cancel (C PCXL):**
  - **No child of C is open** (state NEW, UNACK or LIVE) and C is LIVE: C becomes CXL, cancelState
    CXL, `leavesQty` 0, with a `CXL` event. The unplaced quantity is cancelled with it.
  - **A child is still open** (its cancel was rejected): C keeps its state, cancelState REJ, with a
    `CXL_REJ` event.
  - **C is no longer LIVE** (a fill made it FILLED): cancelState REJ, `CXL_REJ`, "nothing left to
    cancel".
- **Replace (C PMOD):**
  - **Refused** if a child **still open** recorded `REPLACE_REJ` after C's `REPLACE_REQUEST` (D12):
    the tree's `REPLACE_REJ` events after the request event id, joined to the children open now
    (state NEW, UNACK or LIVE, `leavesQty` > 0). A child filled in full counts as answered,
    whatever the venue says afterwards. C's request event id is the latest
    `REPLACE_REQUEST` event of C. Then C keeps its price: pending cleared, cancelState REJ, a
    `REPLACE_REJ` event.
  - **Otherwise** (all answered by `REPLACE`, or filled): C's price becomes `pendingPrice`, pending
    cleared, cancelState null, a `REPLACE` event.
- **The resolution event** is a second event of C in the same transaction. It carries the same cause
  and command (`transaction`), but **no `command_id`**: the `CHILD_*` event already holds C's
  `(order_id, command_id)` key for this command. A new appender overload,
  `appendOrderEvent(order, event, command, cause, recordCommandId=false)`, does this.
- **Every ripple resolves.** `RippleToParentTask` calls the resolver after fills too, since a child
  filled in full is no longer pending (AC-4). It also calls it after the new `CHILD_*` events.

**What "nothing is pending" means (AC-4).** C's cancelState is resolved, and no open child awaits an
answer. A child filled in full is no longer open: its own PCXL or PMOD stays on its row until the
venue's answer ("Too late to cancel") arrives and is recorded as `CXL_REJ`, which changes nothing on
C (D12).

### 6. Guards while a client request is pending

- **Placement** (`ValidatePlacementTask`): refused while C's cancelState is PCXL or PMOD, "a cancel or
  replace is pending on client order C" (D8).
- **A client fan-out** is refused while an open child has its own request pending (D9, §1, §2).
- **A child's own requests** (cancel or replace) while C is PCXL or PMOD are refused in validation,
  "a cancel or replace is pending on client order C": the client's request owns its children until it
  is answered. (A desk cancel of a PMOD child would otherwise take it out of the pending set early.)

**Re-request after a partial cancel (AC-3).** C's cancelState REJ allows a new CANCEL_REQUEST (REJ→
PCXL). The fan-out takes only children still open, those whose cancel was rejected.

### 4. Pending values on orders and messages

- `Order` gains `pendingOrderQty` and `pendingPrice` (`pending_order_qty`, `pending_price`).
- **`OrderMessageMapper`** sets them on `OrderMessage`; `QueryOrderDtoMapper` maps them to
  `OrderDto` automatically by name.
- **`OrderMapper.toOrder`** ignores them: commands never set pending values directly.

### 5. Exchange simulator

- **`ExchangeEngine.handle`:** a change of a known `MKT` order's cancelState into PMOD (`lastCancelState`
  not PMOD) calls `replaceRequest(order, message)`:
  - **The order is open** and `pendingOrderQty` (when given) ≥ the order's `cumQty`: the simulator
    sets `leavesQty = pendingOrderQty − cumQty` (or keeps it for a price-only replace) and sends
    `OrderReplaceCmd`. If `leavesQty` is then 0 the order is done.
  - **Otherwise:** `OrderCancelRejectCmd` "Too late to replace".
- **`CommandSink`** gains `replace(Cause, orderId, commandId)`. `KafkaCommandSink` sends the Avro
  `OrderReplaceCmd`, and `SimulatorMetrics` counts `replace`. Fills already scheduled keep their
  quantities, and the simulator never fills beyond `leavesQty`. Price changes affect only later
  evaluations.

### What-Changes → where

| Proposal bullet | Where |
|---|---|
| Cancel fan-out | `ValidateLifecycleActionTask` (CLI branch); `FanOutToChildrenTask`; `OrderRepository.findOpenChildren` |
| Answers ripple, `CHILD_CXL_REJ` | `ParentEffects`; `RippleToParentTask` |
| Resolution on the last answer | `PendingRequestResolver`; appender overload without `command_id` |
| One request at a time | `ValidateLifecycleActionTask` |
| `OrderReplaceRequestCmd`, `OrderReplaceCmd`, REPLACE_REJECT | contracts; `CommandListener`; `OrderLifecycleCommandProcessor`; `LifecycleAction`; `ValidateLifecycleActionTask`; `ApplyLifecycleActionTask` |
| Client replace rules, price fan-out | `ValidateLifecycleActionTask` (CLI); `FanOutToChildrenTask`; `PendingRequestResolver` |
| Market order replace within the client's unplaced | `ValidateLifecycleActionTask`; `OrderRepository.sumPendingIncreases`; `ValidatePlacementTask` |
| Pending values | changelog 024; `Order`; mappers; contracts |
| Simulator | `ExchangeEngine.replaceRequest`; `CommandSink.replace`; `KafkaCommandSink` |
| Documentation | Knowledge Base Updates |

## Contract Changes

All additive (P-04). Versions: `oms-cmd-api.yml` 3.5.0 → 3.6.0; `oms-query-api.yml` 2.9.0 → 2.10.0.

**`oms-cmd-api.yml`:**

```yaml
# discriminator mapping
          OrderReplaceRequestCmd: '#/components/schemas/OrderReplaceRequestCmd'
          OrderReplaceCmd: '#/components/schemas/OrderReplaceCmd'
    OrderReplaceRequestCmd:
      description: >-
        Asks for a working order's quantity and/or price to change (FIX OrderCancelReplaceRequest 35=G).
        A market order goes PMOD with pending values and the venue confirms (OrderReplaceCmd) or
        refuses (OrderCancelRejectCmd). A client order changes at once when no venue is involved
        (a quantity at least its placed quantity; a price with no open market order) and otherwise fans
        the price out to its open market orders (SPEC-0023).
      allOf:
        - $ref: '#/components/schemas/Command'
        - type: object
          required: [orderId]
          properties:
            orderId: { type: string, minLength: 1 }
            orderQty:
              type: number
              x-field-extra-annotation: "@jakarta.validation.constraints.Digits(integer = 10, fraction = 8)"
            price:
              type: number
              x-field-extra-annotation: "@jakarta.validation.constraints.Digits(integer = 10, fraction = 8)"
    OrderReplaceCmd:
      description: The venue replaced the order with its pending values (FIX ExecutionReport ExecType=5).
      allOf:
        - $ref: '#/components/schemas/Command'
        - type: object
          required: [orderId]
          properties:
            orderId: { type: string, minLength: 1 }
            text: { type: string, maxLength: 255 }
```

**`oms-query-api.yml`:**
- `OrderEventType` gains `REPLACE_REQUEST`, `REPLACE`, `REPLACE_REJ`, `CHILD_CXL_REJ`,
  `CHILD_REPLACE` and `CHILD_REPLACE_REJ`.
- `OrderDto` gains `pendingOrderQty` and `pendingPrice` (number, `Digits(10, 8)`; "the values a
  pending replace asks for (cancelState PMOD); null otherwise").

**Avro (namespace `org.example.common.model.msg`):**

```json
// OrderReplaceRequestCmd.avsc
{"type":"record","name":"OrderReplaceRequestCmd","fields":[
  {"name":"header","type":"org.example.common.model.msg.CommandHeader"},
  {"name":"orderId","type":"string"},
  {"name":"orderQty","type":["null",{"type":"bytes","logicalType":"decimal","precision":18,"scale":8}],"default":null},
  {"name":"price","type":["null",{"type":"bytes","logicalType":"decimal","precision":18,"scale":8}],"default":null}]}
// OrderReplaceCmd.avsc
{"type":"record","name":"OrderReplaceCmd","fields":[
  {"name":"header","type":"org.example.common.model.msg.CommandHeader"},
  {"name":"orderId","type":"string"},
  {"name":"text","type":["null","string"],"default":null}]}
// OrderMessage.avsc, appended last
  {"name":"pendingOrderQty","type":["null",{"type":"bytes","logicalType":"decimal","precision":18,"scale":8}],"default":null},
  {"name":"pendingPrice","type":["null",{"type":"bytes","logicalType":"decimal","precision":18,"scale":8}],"default":null}
```

The contract tests are updated:
- command count 14 → 16 and registrar subjects 17 → 19;
- cmd version 3.6.0;
- 23 event types and the new DTO properties;
- expanded compatibility baselines for the two new commands (generated as in SPEC-0022).

## Data & Persistence

New changelog **`024-pending-replace.yaml`**, included last, with no context: the replica gets the
columns too. 001–023 are untouched.

```yaml
databaseChangeLog:
  - changeSet:
      id: 024-tag-before-pending-replace
      author: oms
      changes:
        - tagDatabase: { tag: before-024-pending-replace }
  - changeSet:
      id: 024-orders-pending-replace
      author: oms
      changes:
        - addColumn:
            tableName: orders
            columns:
              - column: { name: pending_order_qty, type: NUMERIC(18,8) }
              - column: { name: pending_price, type: NUMERIC(18,8) }
      rollback:
        - dropColumn: { tableName: orders, columnName: pending_price }
        - dropColumn: { tableName: orders, columnName: pending_order_qty }
```

- **No backfill:** nothing is pending.
- **New queries:**
  - `OrderRepository.findOpenChildren(parentOrderId)`;
  - `OrderRepository.existsPendingChild(parentOrderId, cancelState)`;
  - `OrderRepository.sumPendingIncreases(parentOrderId)`;
  - `OrderEventRepository.existsByRootOrderIdAndEventAndIdGreaterThan(root, event, id)`;
  - `OrderEventRepository.findTopByOrderIdAndEventOrderByVersionDesc(orderId, event)`.

## Events & Messaging

- **New `Event` values:** `REPLACE_REQUEST`, `REPLACE`, `REPLACE_REJ`, `CHILD_CXL_REJ`,
  `CHILD_REPLACE`, `CHILD_REPLACE_REJ`, counted in `oms_order_events{event}`.
- **Downward causes:** a market order's `CXL_REQUEST`/`REPLACE_REQUEST` from a fan-out names C's
  request event. **Upward causes:** C's `CHILD_*` and resolution events name the market order's
  answer.
- **One command, several events, distinct keys:**
  - **a fan-out:** C plus each child, each on its own order;
  - **a ripple with resolution:** the `CHILD_*` on C holds the key, and the resolution on C has no
    `command_id`.
- **Venue requests** are the market orders' `OrderMessage`s with PCXL or PMOD and pending values,
  through the outbox (P-06), keyed by the root as before.
- **Venue answers** come on the commands topic: `OrderCancelCmd`, `OrderCancelRejectCmd` and the new
  `OrderReplaceCmd`.
- **Idempotency:**
  - a redelivered answer is a duplicate on the child's `(order_id, command_id)`, so it is refused
    before any ripple;
  - a redelivered client request is refused by `DeduplicateCommandTask` (lifecycle pipeline), or by
    the one-request rule.

## Domain, State & Orchestration

**Pipeline.** `OrderLifecyclePipeline` gains `FanOutToChildrenTask` (600). `RippleToParentTask`
(1000) gains resolution. Every state and cancel-state change still goes through the machines:
- client CXL through the client machine;
- cancelState changes through `CancelStateMachineConfig`, which gains the PMOD transitions;
- FILLED after a replace down to `cumQty` through the product machine.

**Errors (P-13).**
- **Refusals** go through `markValidationFailed` and the existing paths: REST 400 `CommandResult`
  for lifecycle commands, Kafka REFUSED.
- **The new messages:**
  - "a cancel or replace is already pending on client order {id}";
  - "orderQty {q} is below the placed quantity {p} of client order {id}; reduce or cancel market
    orders first";
  - "orderQty {q} is below the executed quantity {c}";
  - "replace changes nothing";
  - "orderQty increase {d} of market order {id} exceeds the unplaced quantity {u} of client order
    {c}";
  - "{action} addresses a market order; {id} is a client order".

## Alternatives & Decisions

- **D1 — Fan-out is a pipeline task after the client's event.** It needs C's event version for the
  children's cause, and all of it commits in one transaction.
  - Rejected: a separate "fan-out service" invoked by the processor. Same effect, but outside the
    pipeline's observation and rollback.
- **D2 — Pending outcome from current rows, refusal from events.**
  - **"Is anything still pending?"** is answered from the children's current state and cancelState,
    a query under the root lock. Deterministic, with no saga state (review §6).
  - **"Was a replace refused?"** can't be read from the rows: cancelState REJ also follows older
    refusals. So it is read from the tree's events after C's request, by `root_order_id` and id
    (SPEC-0022's index).
  - Rejected: a `pending_requests` table. The review reserves it for per-child pending values;
    here all children get the client's price.
- **D3 — The resolution event carries no `command_id`.** It is C's second event for the same command;
  the `CHILD_*` event holds the dedup key.
  - Rejected: a synthetic command id (`<id>:resolve`). It invents ids that look like real commands.
- **D4 — Replace refusals reuse `OrderCancelRejectCmd`,** as FIX does (CxlRejResponseTo 2). The
  order's cancelState PMOD tells it apart. Rejected: a new `OrderReplaceRejectCmd` for the same
  message.
- **D5 — The client's price applies only when every open market order accepted** (proposal,
  approved). A quantity decrease below `placeQty` is refused (approved).
- **D6 — Pending increases are reserved against the unplaced quantity,** in both the child replace
  validation and `ValidatePlacementTask`. Otherwise a placement could take what a pending increase
  will need when the venue confirms.
- **D7 — The simulator's replace sets `leavesQty`, not scheduled fills.** Fills already in flight
  keep their slice sizes, and it never fills beyond `leavesQty`. Enough to exercise the protocol.
- **D8 — No placement while the client's request is pending.** A market order placed during PCXL would
  be open when the last answer arrives, so the cancel would resolve as refused with a false reason;
  during PMOD it would keep the old price while C takes the new one. Refusing keeps "one request at
  a time" true for the whole tree. Rejected: fanning the request out to the new order at placement;
  more code for a case a desk can avoid by waiting.
- **D9 — No client fan-out while a child has its own request pending.** Otherwise the fan-out skips that
  child, yet its unrelated answer decides C. Rejected: sending a cancel to a PMOD child (PMOD→PCXL),
  since the venue would then hold two requests for one order and its replace answer would arrive on
  a PCXL row. A quantity-only client replace is not affected: it asks no child.
- **D10 — A client quantity decrease counts pending increases** (completes D6): `orderQty` must be at
  least `placeQty` plus `pendingIncreases(C)`, so a confirmed increase can never overplace C.
- **D11 — Every market order event under a pending client may resolve it,** not only those with a parent
  effect. A child that leaves the pending set another way (an administrative CLOSE) then resolves C
  instead of leaving it PCXL or PMOD for good. The CLOSE itself still returns no quantity, as in
  SPEC-0022 (follow-up).
- **D12 — Only an open child's refusal keeps the client's price.** A child filled in full counts as
  answered (AC-4), so a venue's late "Too late to replace" on it no longer decides C, and the
  outcome does not depend on the order in which answers arrive.
- **D13 — A price only for priced order types** (LIMIT, STOP_LIMIT), as §2 always required; the check
  was missing. A client price fan-out leaves out market orders of other types; with none priced
  and open, the price applies to the client at once (REPLACE_CLIENT).
- **D14 — State and cancel-state changes go through the machines (P-10).** `FanOutToChildrenTask` and
  `PendingRequestResolver` check each cancel-state change with `CancelStateMachineConfig`, and
  validation checks LIVE → FILLED with the order's state machine before a replace that leaves
  nothing open, both at the request and at the venue's confirm, where a pending quantity below
  what has filled since is refused.
- **Dependencies and build (P-17):** none. One changelog, two Avro records, contract additions.

## Risks & Mitigations

- **Many events in one transaction for a large tree.** A fan-out writes 1 + n events and n outbox
  rows. Trees are small (a handful of market orders), and the transaction is bounded by the
  children.
- **A pending request outliving its answers** (a lost venue answer). C stays PCXL or PMOD until the
  desk acts, the same as a standalone order today. A timeout is out of scope.
- **Concurrency.**
  - Every answer takes the root lock first. The resolver therefore sees a consistent set of
    children, and exactly one answer finds none pending and resolves (AC-12, tested concurrently).
  - A fill racing a cancel answer is serialised the same way.
- **The client changes state under a pending cancel** (fully filled by a ripple). The resolver
  records `CXL_REJ` "nothing left to cancel" instead of forcing an illegal transition.
- **The simulator and older oms-core.** The new fields are optional. Without PMOD nothing changes.
- **A request that reaches a market order the venue never acknowledged.** The OMS has no UNACK → CXL, so
  a venue that cancels without acknowledging first would leave the child, and C, pending. The
  simulator, like FIX venues, acknowledges first; a direct UNACK → CXL is a follow-up.
- **A CLOSE of an open child returns no quantity** (SPEC-0022 behaviour). D11 makes sure it still
  resolves C; the quantity return is a follow-up.

## Test Strategy

Integration tests extend SPEC-0022's `AbstractOrderTreeIntegrationTest`, with new helpers
`cancelRequest`, `replaceRequest`, `venueCancel`, `venueCancelReject` and `venueReplace`.

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration | `ClientCancelFanOutIntegrationTest#cancelRequestFansOutToOpenMarketOrders` | C PCXL, LIVE, `CXL_REQUEST`. M1 and M2 PCXL with `CXL_REQUEST` caused by C's event. M3 unchanged. M1 and M2 published with PCXL (consumed records) |
| AC-1 | unit (simulator) | `ExchangeEngineTest` (existing PCXL tests) | the simulator answers each PCXL market order |
| AC-2 | integration | `ClientCancelFanOutIntegrationTest#lastCancelAnswerCancelsTheClient` | the AC's quantities, states and the last two events with causes |
| AC-3 | integration | `ClientCancelFanOutIntegrationTest#partialCancelLeavesClientLiveWithCancelRejected`, `#reRequestFansOutToStillOpenOnly` | C LIVE with cancelState REJ, `placeQty` 400, the events; M1 REJ; the re-request touches only M1 |
| AC-4 | integration | `ClientCancelFanOutIntegrationTest#fillDuringPendingCancelCountsAsAnswered` | M1 FILLED; after M2's cancel, C CXL with `cumQty` 400 and `leavesQty` 0, no open child pending |
| AC-5 | integration | `ClientCancelFanOutIntegrationTest#secondRequestWhilePendingIsRefused`, `ClientReplaceIntegrationTest#requestWhilePriceReplacePendingIsRefused` | cancel or replace on C while PCXL, and while PMOD, refused, no change anywhere |
| AC-1, AC-5 (D8, D9) | integration | `ClientCancelFanOutIntegrationTest#placementWhilePendingIsRefused`, `#fanOutRefusedWhileChildRequestPending` | placement from C while PCXL refused; a client cancel or price replace refused while a child is PMOD; nothing changes |
| AC-2 (D11) | integration | `ClientCancelFanOutIntegrationTest#closeOfLastPendingChildResolves` | the last pending child closed administratively: C resolves |
| AC-6 | integration | `ClientReplaceIntegrationTest#quantityWithinPlacedAppliesAtOnce`, `#quantityBelowPlacedOrFilledIsRefused` | 800 and 1500 applied with `REPLACE`, no PMOD on any market order, nothing published with PMOD; 600 and 50 refused |
| AC-7 | integration | `ClientReplaceIntegrationTest#priceFansOutToOpenMarketOrders` | C PMOD with pending price; M1 and M2 PMOD, causes; published with PMOD and pending price |
| AC-8 | integration | `ClientReplaceIntegrationTest#allReplacedAppliesClientPrice` | each market order's price, `REPLACE`, `CHILD_REPLACE`; C's price, cleared, `REPLACE` caused by the last |
| AC-9 | integration | `ClientReplaceIntegrationTest#oneRefusalKeepsClientPrice` | M2 REJ, unchanged, `REPLACE_REJ`; C REJ with its price, `REPLACE_REJ`; M1 at 171 |
| AC-4, AC-9 (D12) | integration | `ClientReplaceIntegrationTest#filledChildsLateRefusalDoesNotDecide` | a child filled in full during PMOD, then refused by the venue: C still takes the price after the other answers |
| AC-6 (D10, D13) | integration | `ClientReplaceIntegrationTest#decreaseCountsPendingIncreases`, `MarketOrderReplaceIntegrationTest#priceOnUnpricedTypeIsRefused` | C to 700 with a pending +300 refused; a price on a MARKET order refused |
| AC-10 | integration | `MarketOrderReplaceIntegrationTest#replaceRequestAndConfirm`, `#belowFilledIsRefused` | S PMOD with pending values, published; confirm gives 80, 50, 172; 20 refused |
| AC-10 | unit (simulator) | `ExchangeEngineReplaceTest#confirmsAPendingQuantityAtLeastFilled`, `#refusesAQuantityBelowFilled`, `#refusesAPendingQuantityBelowFilledWhileOpen`, `#priceOnlyReplaceIsConfirmed` | sink calls, and `leavesQty` afterwards |
| AC-10 | unit | `CommandListenerTest` (the two Avro replace commands) | Kafka mapping to the command API models |
| AC-11 | integration | `MarketOrderReplaceIntegrationTest#placedMarketOrderReplaceRipplesPlaceQty`, `#increaseBeyondClientUnplacedIsRefused`, `#pendingIncreaseIsReservedAgainstPlacement` | C `placeQty` 800 with `CHILD_REPLACE`; 800 refused; a placement can't take a pending increase |
| AC-12 | integration | `TreeRequestConcurrencyIntegrationTest#concurrentAnswersResolveOnce` | answers for M1 and M2 and a fill of M1 at once, 5 rounds: one resolution event, quantities, contiguous versions, no FAILED |
| AC-13 | integration | `ClientReplaceIntegrationTest#pendingValuesAreVisibleAndCleared`; `ClientCancelFanOutIntegrationTest#causesAndReplay` | `OrderDto` pending values while PMOD, none after; causes both ways; `replay` equals the row (state, cancelState, quantities, price, pending values) for C and each Mi |
| AC-1–13 | unit | `ParentEffectsTest` (new rows), `PendingRequestResolverTest`, `OrderStateMachinesTest`/`CancelStateMachineConfigTest` (PMOD transitions) | the effect table, resolution decisions, transitions |

Regression:
- the SPEC-0022 suites (placement, ripple, concurrency, client orders);
- `OrderLifecycleCommandProcessorTest`;
- contract tests;
- the whole simulator suite.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | comply | New and changed OpenAPI and Avro only in oms-contracts |
| P-02 | Specification before code, generated models only | comply | Contract task first; generated commands and fields; contract tests updated |
| P-03 | Never edit generated code | comply | Regenerate only |
| P-04 | Contracts evolve compatibly | comply | Additive: two commands, optional fields with null defaults, enum values added to responses; versions bumped; Avro compatibility baselines |
| P-05 | Every state change is recorded in the event log | comply | Every client and child change (fan-out, answer, ripple, resolution) appends its event in the same transaction, with causes; replay equals rows (AC-13) |
| P-06 | Kafka only through the transactional outbox | comply | Venue requests are outbox-published order messages; answers come as commands |
| P-07 | Schema changes through new Liquibase changesets | comply | New `024-pending-replace.yaml`; earlier changesets untouched |
| P-08 | Concurrency and idempotency are explicit | comply | Root lock for every request and answer; resolution under it (AC-12); dedup per order and command; one request at a time on a client order; pending increases reserved (D6) |
| P-09 | Commands and queries stay separate | comply | Commands through the lifecycle processor; the query API only gains fields |
| P-10 | State transitions go through the state machine and task pipeline | comply | PMOD transitions added to `CancelStateMachineConfig`; every cancel-state change in fan-out and resolution, and LIVE → FILLED by a replace, checked against the machines (D14); client CXL through the client machine; all changes in pipeline tasks (validate, apply, save, publish, fan-out, ripple) |
| P-11 | Layering and conventions | comply | Tasks in `service.lifecycle` and `service.tree`; repositories; mappers by name |
| P-12 | Jackson 3 only | comply | No new data binding |
| P-13 | Errors and validation follow the framework specs | comply | Refusals via `markValidationFailed`, existing lifecycle error paths; messages listed |
| P-14 | Test first, every AC is proven by an automated test | comply | Test Strategy maps every AC; tasks write tests first |
| P-15 | Observability | comply | Pipeline and task spans include `FanOutToChildrenTask`; new events counted; the simulator counts replaces; logs carry order ids |
| P-16 | Security | comply | Inputs validated (quantity, price, target); no secrets |
| P-17 | Simplicity and dependencies | comply | No new library; no saga runtime; resolution decided by a query under the lock |
| P-18 | Modules build standalone | comply | Verify runs contracts, oms-core, simulator, streaming service, price service |
| P-19 | Documentation follows behaviour | comply | KB pages below |

## Knowledge Base Updates

- `domain/concepts/order-replace.md`: implementation status. Replace of quantity and price is built
  (no `clOrdId` chain, no other fields); cancel and replace propagation for two-level trees is built;
  the rest of the document is design.
- `capabilities/order-replace.md`: maturity implemented (partial); behaviour.
- `capabilities/order-cancellation.md`: client cancel fan-out, resolution, partial outcomes.
- `capabilities/order-capture.md` (tree section): requests downward, refusals updated.
- `domain/model/order-state.md`: PMOD transitions; REPLACE_REQUEST, REPLACE, REPLACE_CLIENT and
  REPLACE_REJECT; client resolution.
- `domain/model/order-event.md`: the six events; causes downward; resolution events without
  `command_id`.
- `domain/model/order.md`: `pendingOrderQty`, `pendingPrice`.
- `domain/interfaces/command-api.md`, `message-api.md`, `query-api.md`: the commands, the fields, the
  event types.
- `architecture/context/exchange-simulator.md`: replace handling.
- `architecture/concepts/target-architecture.md` §10: the fan-out row in place.
