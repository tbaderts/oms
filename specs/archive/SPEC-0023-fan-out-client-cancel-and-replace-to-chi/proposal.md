# Proposal — SPEC-0023: Fan out client cancel and replace to children

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

SPEC-0022 built the upward half of order trees: a client order (`leg` CLI) with market orders
(`leg` MKT) placed from it, whose fills, rejects, cancels and expiry ripple up in the market order's
transaction. The downward half is missing, and the desk notices it at once.

**Cancel.**
- **Without open market orders**, a client's cancel request cancels the client order at once.
- **With open market orders it is refused**, "fan-out is SPEC-0023". To get out of a working client
  order the desk must cancel every market order by hand and then cancel the client order. The OMS
  gives no single view of whether the client's cancel succeeded.

**Replace.** It does not exist at all, not even for a standalone order: there is no command, schema
or handler ([Order Replace](../../../oms-knowledge-base/capabilities/order-replace.md), planned).
- `CancelState` has a `PMOD` value nothing sets.
- The simulator has no replace protocol.
- A client cannot amend a working order's quantity or price.

The architecture review of 2026-10-30 (§6, roadmap ticket F) designs the downward half:
- **Cancel.** A client cancel puts the client order and every market order with open quantity
  pending, in one transaction, and sends one venue cancel per market order.
- **Answers.** Each venue answer ripples up. The client order resolves when the last market order
  has answered.
- **Partial outcomes are first-class:** some market orders cancelled and one rejected leaves the
  client LIVE with its cancel rejected, and the desk decides again.
- **Replace follows the same shape,** with PMOD and pending values. A quantity change the unplaced
  quantity absorbs completes without asking a venue.

**Cost of doing nothing.**
- Client cancels stay a manual, multi-step desk operation without an outcome on the client order.
- Amendments are impossible.
- Booking and the blotter see client orders that the desk cannot steer.

## What Changes

### Cancel fan-out

- **`OrderCancelRequestCmd` on a client order with open market orders** (state NEW, UNACK or LIVE,
  with open quantity, and no cancel pending) no longer refuses. In one transaction under the root
  lock:
  - the client's cancelState becomes PCXL (its state stays LIVE), with a `CXL_REQUEST` event;
  - every open market order's cancelState becomes PCXL, with a `CXL_REQUEST` event naming the
    client's event as its cause;
  - each market order is published with PCXL. That is the venue cancel request, exactly as for a
    standalone market order today, so the venue (simulator) answers each separately.

  Without an open market order the request still cancels the client order at once (SPEC-0022).
- **Each venue answer ripples up as today,** and is recorded on the client order:
  - `OrderCancelCmd` → `CHILD_CXL`, `placeQty` reduced by the open quantity;
  - `OrderCancelRejectCmd` → a new `CHILD_CXL_REJ`, quantities unchanged.
- **Resolution, decided in the transaction of the answer that leaves no market order pending:**
  - **No market order of the client is still open:** the client is cancelled. State CXL,
    cancelState CXL, `leavesQty` 0, a `CXL` event. Its fills stay in `cumQty`.
  - **Some market order is still open** (its cancel was rejected): the client stays LIVE with
    cancelState REJ and a `CXL_REJ` event. Its `placeQty` reflects what was cancelled. A new cancel
    request fans out again, to the still-open market orders only.
- **A market order filled in full while its cancel is pending** counts as answered: it is no longer
  open.
- **One request at a time on a client order.** A cancel or replace request on a client order whose
  cancel or replace is already pending is refused.

### Replace

- **New command `OrderReplaceRequestCmd` (REST and Kafka).** It carries `orderId`, and an optional
  new `orderQty` and/or `price`, at least one of them, each different from the current value.
  - **Always refused:** a quantity below `cumQty`, a target that isn't LIVE, or a target with a
    cancel or replace already pending.
- **On a client order:**
  - **Quantity only, with the result at least `placeQty`** (the unplaced quantity absorbs it, up or
    down): applied at once in one transaction. `orderQty` and `leavesQty` change, a `REPLACE` event
    is recorded, and nothing reaches a venue.
  - **Quantity below `placeQty`:** refused, "reduce or cancel market orders first". Deciding which
    market order gives up quantity is the desk's.
  - **Price, with open market orders:** fans out like cancel.
    - The client's cancelState becomes PMOD with `pendingPrice`, and a `REPLACE_REQUEST` event.
    - Each open market order becomes PMOD with the same `pendingPrice` and a `REPLACE_REQUEST`
      caused by the client's.
    - Each is published with PMOD and its pending values: the venue replace request.
  - **Price, without open market orders:** applied at once, as for quantity.
  - **Quantity and price together:** the quantity part follows the quantity rules, and must fit
    within the unplaced quantity; the price part fans out.
- **On a market order** (standalone, or placed from a client order, by the desk):
  - **The request.** cancelState becomes PMOD with `pendingOrderQty`/`pendingPrice`, and a
    `REPLACE_REQUEST` event; it is published with PMOD.
  - **A quantity increase on a placed market order** must fit within its client's unplaced quantity,
    else it is refused.
- **Venue answers:**
  - **New command `OrderReplaceCmd`** (FIX ExecutionReport ExecType 5, replaced): applies the pending
    values. `orderQty`, `leavesQty` = `orderQty − cumQty`, and `price` change; pending values are
    cleared; cancelState is cleared; a `REPLACE` event is recorded.
  - **`OrderCancelRejectCmd` on an order in PMOD** (FIX OrderCancelReject, CxlRejResponseTo 2): the
    replace was refused. Pending values are cleared, cancelState becomes REJ, and a `REPLACE_REJ`
    event is recorded; the order keeps its values.
- **Ripple up from a placed market order:**
  - **Replaced:** a new `CHILD_REPLACE`. The client's `placeQty` changes by the market order's
    `orderQty` change.
  - **Replace refused:** a new `CHILD_REPLACE_REJ`.
  - **When the client's price replace is pending, the last answer resolves it:**
    - **Every market order replaced:** the client's price becomes the pending price, PMOD is cleared,
      and a `REPLACE` event is recorded.
    - **Any refused:** the client keeps its price, cancelState becomes REJ, and a `REPLACE_REJ`
      event is recorded. The market orders that accepted keep their new price, a first-class
      partial outcome for the desk.
- **A fill during PMOD** applies to the current, not the pending, values, as at a venue. A market
  order filled in full counts as answered.

### Contracts, data and simulator

- **Contracts (additive):**
  - new commands `OrderReplaceRequestCmd` and `OrderReplaceCmd` (OpenAPI and Avro);
  - `pendingOrderQty` and `pendingPrice` on `OrderMessage` and `OrderDto`;
  - `OrderEventType` gains `REPLACE_REQUEST`, `REPLACE`, `REPLACE_REJ`, `CHILD_CXL_REJ`,
    `CHILD_REPLACE` and `CHILD_REPLACE_REJ`.
- **Data:** `orders` gains `pending_order_qty` and `pending_price`, nullable, in a new changeset.
  Nothing is backfilled.
- **Exchange simulator:** it answers a market order's PMOD.
  - **Replace accepted** (`OrderReplaceCmd`) when the pending quantity is at least what is filled;
    it then works the order with the new values.
  - **Otherwise** `OrderCancelRejectCmd` with reason "too late to replace".
  - It never acts on client orders (SPEC-0022).
- **Documentation:**
  - the order-replace concept and capability become built, for what this ticket builds;
  - the cancellation and order-capture capabilities describe the fan-out;
  - the state and event pages list the new values.

## Scope

### In scope

- **Cancel:** fan-out from a client order, ripple of each answer including the new `CHILD_CXL_REJ`,
  resolution on the last answer, and a re-request after a partial outcome.
- **Replace on any order:**
  - quantity and/or price;
  - pending values and PMOD;
  - venue confirm and refuse;
  - the simulator protocol.
- **Replace on client orders:** immediate quantity changes within `placeQty`, and price fan-out with
  resolution on the last answer.
- **Ripple:** of market order replace answers to the client.
- **Everything runs under SPEC-0022's root lock** and in single transactions, with tests for each AC
  and knowledge-base updates.

### Out of scope

- **Distributing a client quantity decrease over its market orders** (which one gives up how much).
  It is refused; the desk replaces or cancels market orders itself.
- **Replacing fields other than quantity and price:** time in force, order type, account,
  instrument, side.
- **FIX `clOrdId` chaining on replace** (new `clOrdId`, `origClOrdId`). The OMS keeps the order's
  `clOrdId`; a FIX gateway would map the chain.
- **Cancel or replace of grouped orders,** and trees deeper than two levels.
- **A request while another is pending** (cancel during PMOD, replace during PCXL) on a client
  order. It is refused, as is a cancel request on an order already PCXL.
- **oms-ui screens** for cancel and replace of trees.
- **Busts and corrections** (SPEC-0030).

## Acceptance Criteria

The tree used below: client order C, `orderQty` 1000, LIVE, with market orders M1 (400, LIVE,
`cumQty` 100), M2 (300, UNACK) and M3 (rejected), so `placeQty` 700 and `cumQty` 100.

- **AC-1** — Given the tree, when `OrderCancelRequestCmd(C)` is processed, then, in one transaction:
  - C is LIVE with cancelState PCXL and a `CXL_REQUEST` event;
  - M1 and M2 have cancelState PCXL, each with a `CXL_REQUEST` event whose cause is C's event;
  - M3 is unchanged;
  - M1 and M2 are published with PCXL;
  - the exchange simulator answers each of M1 and M2.
- **AC-2** — Given AC-1, when the venue cancels M1 and then M2, then:
  - **after M1:** C is still PCXL, `placeQty` 400, with `CHILD_CXL`;
  - **after M2:** C is CXL, cancelState CXL, `leavesQty` 0, `cumQty` 100, `placeQty` 100. Its last
    events are `CHILD_CXL` then `CXL`, both caused by M2's `CXL`.
- **AC-3** — Given AC-1, when the venue rejects M1's cancel and cancels M2, then:
  - **C after the last answer:** LIVE, cancelState REJ, `placeQty` 400. Its events include
    `CHILD_CXL_REJ`, `CHILD_CXL` and, on the last answer, `CXL_REJ`.
  - **M1:** LIVE with cancelState REJ.
  - **A new cancel request on C:** puts only M1 in PCXL.
- **AC-4** — Given AC-1, when M1 is filled for its remaining 300 before its cancel is answered, and
  M2 is cancelled, then:
  - M1 is FILLED and counts as answered;
  - after M2's answer C is CXL with `cumQty` 400 and `leavesQty` 0, and nothing is pending.
- **AC-5** — Given C with cancelState PCXL or PMOD, when another `OrderCancelRequestCmd` or
  `OrderReplaceRequestCmd` addresses C, then it is refused, and nothing changes on C or its market
  orders.
- **AC-6** — Given C (1000, `placeQty` 700, `cumQty` 100), when `OrderReplaceRequestCmd(C, orderQty)`
  is processed, then:
  - **800:** C has `orderQty` 800 and `leavesQty` 700, with a `REPLACE` event, in one transaction.
    No market order changes, and nothing is published with PMOD.
  - **1500:** the same, with `orderQty` 1500.
  - **600 (below `placeQty`):** refused, naming the placed quantity 700.
  - **50 (below `cumQty`):** refused.
- **AC-7** — Given the tree, when `OrderReplaceRequestCmd(C, price 171)` is processed, then, in one
  transaction:
  - C has cancelState PMOD, `pendingPrice` 171, and a `REPLACE_REQUEST` event;
  - M1 and M2 have cancelState PMOD and `pendingPrice` 171, each with a `REPLACE_REQUEST` caused by
    C's event;
  - both are published with PMOD and `pendingPrice`.
- **AC-8** — Given AC-7, when the venue replaces M1 and M2 (`OrderReplaceCmd`), then:
  - each has price 171, no pending values, no cancelState, a `REPLACE` event, and a `CHILD_REPLACE`
    on C;
  - after the last, C has price 171, no pending price, no cancelState, and a `REPLACE` event caused
    by the last market order's `REPLACE`.
- **AC-9** — Given AC-7, when the venue replaces M1 and refuses M2's replace (`OrderCancelRejectCmd`),
  then:
  - M2 keeps its price, with cancelState REJ, no pending values, and a `REPLACE_REJ`;
  - C keeps its price, with cancelState REJ, no pending price, and a `REPLACE_REJ` on the last
    answer;
  - M1 has price 171.
- **AC-10** — Given a standalone market order S (100, LIVE, `cumQty` 30), when
  `OrderReplaceRequestCmd(S, orderQty 80, price 172)` is processed, then S is PMOD with
  `pendingOrderQty` 80 and `pendingPrice` 172, and is published so.
  - **The venue confirms:** S has `orderQty` 80, `leavesQty` 50 and price 172.
  - **`orderQty` 20 (below `cumQty`):** refused.
  - **The simulator:** confirms a pending quantity at least its filled quantity, and refuses one
    below it with `OrderCancelRejectCmd`.
- **AC-11** — Given M1 placed from C (C `placeQty` 700 of 1000), when a replace request addresses
  M1, then:
  - **`OrderReplaceRequestCmd(M1, orderQty 500)` and the venue confirms:** C's `placeQty` is 800,
    with `CHILD_REPLACE`.
  - **A request for `orderQty` 800 (more than C's unplaced 300 allows):** refused.
- **AC-12** — Given AC-1 in flight, when the cancel answers for M1 and M2 and a fill of M1 are
  processed concurrently, then:
  - C resolves exactly once;
  - its quantities equal the sum of the applied changes, with contiguous versions;
  - no command fails with a concurrency error.
- **AC-13** — Given the cancel and replace flows above, when the orders and their events are read,
  then:
  - `GET /api/query/orders/{id}` shows `pendingOrderQty`/`pendingPrice` while pending, and none
    after;
  - every client event a market order's answer caused names that event (`causedByOrderId`/
    `causedByVersion`);
  - every market order request caused by a client request names the client's event;
  - replay of each order equals its stored row.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-contracts, oms-core, oms-exchange-simulator, oms-knowledge-base; consumers built by verify: oms-streaming-service, oms-price-service |
| Contracts (OpenAPI / Avro) | All additive:<br>- **cmd API (minor bump):** `OrderReplaceRequestCmd` and `OrderReplaceCmd`.<br>- **Avro:** new `OrderReplaceRequestCmd.avsc` and `OrderReplaceCmd.avsc`; `pendingOrderQty` and `pendingPrice` on `OrderMessage` (default null).<br>- **query API (minor bump):** the same two fields on `OrderDto`, and six new `OrderEventType` values |
| Data (tables, migrations) | New changelog: `orders.pending_order_qty` and `orders.pending_price`, NUMERIC(18,8), nullable, no backfill. The replica receives the columns through `ReplicaSchema` (SPEC-0052) |
| Events / Kafka topics | No new topic. Market orders are published with PCXL or PMOD as their venue request; the commands topic carries the two new command types |
| Consumers (oms-ui, oms-mcp-server, downstream) | **Simulator:** answers PMOD. **oms-ui and oms-streaming-service:** unchanged; they see new event types and optional fields. **Booking:** sees replaced quantities in `OrderExecution` as before |
| Knowledge base | `domain/concepts/order-replace.md` (status, built behaviour), `capabilities/order-replace.md`, `capabilities/order-cancellation.md`, `capabilities/order-capture.md` (tree section), `domain/model/order-state.md`, `order-event.md` and `order.md`, `domain/interfaces/command-api.md`, `message-api.md` and `query-api.md`, `architecture/context/exchange-simulator.md`, `architecture/concepts/target-architecture.md` §10 |

## Open Questions

- [resolved] Replace is not built even for a standalone order. Is building it here in scope? →
  assumption: yes. The Goal asks for `OrderReplaceRequestCmd` with PMOD and pending values, and a
  tree's replace needs the market order's replace protocol underneath.
  - It is large. The approval can split it: cancel fan-out here (AC-1 to AC-5, AC-12, part of
    AC-13), and replace as a follow-up ticket.
- [resolved] Where does a client quantity decrease below `placeQty` go? → assumption: refused. The
  desk chooses which market orders to reduce or cancel. Automatic distribution is a later decision.
- [resolved] When does a client's price change take effect? → assumption: only when every open
  market order has accepted the new price.
  - On any refusal the client keeps its price, cancelState REJ.
  - The market orders that accepted keep theirs, a partial outcome the desk sees and decides on.
- [resolved] What does a client cancel do with the unplaced quantity? → assumption: on full success
  the whole client order is cancelled (`leavesQty` 0), the unplaced part included. On a partial
  outcome nothing unplaced is cancelled; the desk decides.
- [resolved] One outstanding request per client order? → assumption: yes. A cancel or replace on a
  client order with PCXL or PMOD is refused, as the cancel state machine today refuses PCXL → PCXL.
- [resolved] `clOrdId` on replace → assumption: unchanged (no FIX `origClOrdId` chain in the OMS).
- [resolved] Pending values → assumption: `pending_order_qty` and `pending_price` columns on
  `orders`, not a separate `pending_requests` table. The review asks for that table only once
  replace carries pending values per child; here every market order of a fan-out gets the client's
  pending price, so columns suffice.
- [deferred] oms-ui cancel and replace of trees → safe: the commands and the query API carry
  everything.
