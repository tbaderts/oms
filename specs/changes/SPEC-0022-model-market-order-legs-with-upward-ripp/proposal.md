# Proposal — SPEC-0022: Model market order legs with upward rippling

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The OMS manages single orders only. Every order that `OrderCreateCmd` creates is sent straight to the
venue: it goes NEW → UNACK, and the exchange simulator acks and fills it. High-touch flow needs two
legs:
- a **client order** (leg `CLI`), the client's intent, which the desk works;
- one or more **market orders** (leg `MKT`), each a slice of it sent to a venue.

The client order's quantities follow from its market orders
([quantity-calculation paper](../../../oms-knowledge-base/domain/concepts/order-quantity-calculations.md)).

**Half of it exists already, unused.**
- `orders` has `leg`, `parentOrderId`, `rootOrderId` and `placeQty`, and `OrderDto` exposes `leg` and
  `placeQty`.
- Nothing populates them: `OrderMapper` ignores `leg` and `placeQty`, and a root's `rootOrderId` is
  null.
- `OrderStateMachines` has one configuration for all orders. No command creates a child, nothing
  carries a market order's changes to its client order, and the simulator answers every order it
  sees in UNACK, whatever its leg.

The architecture review of 2026-10-30 (section 6, roadmap ticket E) designs the first phase. **This
ticket is the upward half:**
- legs;
- a command that places a market order;
- the root-first lock;
- the ripple of placement, fills, venue rejects and cancels from the market order to its client
  order, inside the market order's transaction.

**SPEC-0023 is the downward half:** a client cancel or replace fanned out to the children, and the
client order resolving when the last child answers.

**Prerequisites this designs against** (ticket log):
- the root-first lock builds on SPEC-0048's row lock (`findLockedByOrderId`);
- the causation columns extend SPEC-0049's event metadata (`correlation_id` and `causation_id`
  exist; `root_order_id`, `caused_by_order_id` and `caused_by_version` don't).

**Cost of doing nothing.**
- Trees stay a concept paper.
- `placeQty` stays empty.
- Booking can't see a client order with its fills, since SPEC-0019's `OrderExecution` already carries
  `leg` and `rootOrderId` that are never set.
- SPEC-0023 has nothing to build on.

## What Changes

- **Legs on create (additive).** `OrderCreateCmd`'s order gets an optional `leg`.
  - **No leg, or `MKT`: today's behaviour, unchanged.** A standalone market order is its own root,
    goes NEW → UNACK, and the venue acks and fills it. This keeps oms-ui order entry, the load suite,
    mission control and the simulator working as they do.
  - **`CLI`: a client order.** It stays in the OMS: NEW → LIVE when the OMS accepts it, with
    `placeQty` 0. It is never sent to a venue.
  - **Every new order** gets its `leg`, and a root gets `rootOrderId` = its own `orderId`.
  - **Existing rows** are backfilled: `leg` `MKT`, and `rootOrderId` = `orderId` where null. All
    existing orders are standalone.
- **`OrderPlaceCmd` (new command, REST and Kafka).** It places a market order for a quantity of a
  LIVE client order.
  - It carries the client `orderId` and `orderQty`, and optionally `ordType`, `price`,
    `timeInForce` and `exDestination`, which otherwise come from the client order.
  - **The child.** Leg `MKT`, `parentOrderId` = the client order, `rootOrderId` = the client's
    root. It copies the client's side, instrument, account and session, gets a generated `clOrdId`,
    and goes NEW → UNACK to the venue like any market order.
  - **The client.** Its `placeQty` grows by the child's `orderQty`, in the same transaction.
  - **Refused:**
    - placing more than the unplaced quantity (`orderQty − placeQty`);
    - a zero or negative quantity;
    - a target that is not a LIVE `CLI` order.
- **Upward rippling, in the market order's transaction.**
  - **Fills.** A fill on a market order updates its client order in the same transaction: `cumQty`
    grows by `lastQty`, `leavesQty` is `orderQty − cumQty`, and `avgPx` is fill-weighted. The client
    goes FILLED when `leavesQty` reaches 0.
    - Executions stay on the market order; the client order has none.
  - **Rejects.** A venue reject of a market order reduces the client's `placeQty` by the child's
    `orderQty`.
  - **Cancels and expiry.** A cancel (confirmed or unsolicited) or expiry of a market order reduces
    it by the child's open `leavesQty`. The client stays LIVE.
  - **Events.** Each change appends one `order_events` row per affected order: the child's as
    today, and the client's with a new event type `PLACE`, `PARTIAL_FILL`, `FILL`, `CHILD_REJ`,
    `CHILD_CXL` or `CHILD_EXP`. Both orders publish, keyed by `rootOrderId` as today.
- **Root-first lock.** Every command that changes a tree member (create, place, accept, fill, bust,
  reject, cancel, cancel request, cancel reject, expire, close) locks the root order's row first,
  then the member.
  - Writes to one tree are serialised, and different trees run in parallel.
  - A standalone order is its own root, so for today's orders nothing changes.
- **Commands a client order refuses.** Venue-side commands (`OrderAcceptCmd`, `OrderRejectCmd`,
  `OrderCancelCmd`, `OrderCancelRejectCmd`, `ExecutionCreateCmd`) on a `CLI` order are refused: they
  address the market order.
  - An `OrderCancelRequestCmd` on a `CLI` order with no child holding open quantity cancels it at
    once: CXL, `leavesQty` 0, nothing to ask a venue.
  - With an open child it is refused. Fanning the cancel out to the children is SPEC-0023.
- **Event log columns.** `order_events` gets three new columns:
  - `root_order_id`, on every new event;
  - `caused_by_order_id` and `caused_by_version`, on a client event that a child's event caused,
    naming that event.

  A tree's history is then one query by `root_order_id`, ordered by id. The query API's
  `OrderEventDto` exposes the three fields, and `OrderEventType` gains the four new values
  (additive).
- **Messages (additive).** `OrderMessage.avsc` gets `leg` and `placeQty`, both optional with default
  null. `Order.avsc`, the command payload, gets `leg`.
- **Exchange simulator.** It acts only on orders whose `leg` is `MKT`. A `CLI` order, or a message
  without a leg, gets no NewOrderSingle, ack or fill.
- **Documentation.**
  - The order-grouping and quantity pages describe what is built.
  - The state-machine page describes the two leg configurations.
  - The command API and message pages are updated.

## Scope

### In scope

- `leg`, `parentOrderId` and `rootOrderId` set on create and place, and the backfill of existing
  orders.
- A `CLI` state configuration: NEW → LIVE on acceptance; then FILLED, CXL, EXP and CLOSED, with
  FILLED → LIVE on a bust as today. `MKT` keeps today's configuration.
- `OrderPlaceCmd` in the command API (REST) and on the commands topic (Avro), with its validation.
- Upward ripple of placement, fills (including SPEC-0044 busts and corrections of a child's fill),
  venue rejects, cancels and expiry, with client `placeQty`, `cumQty`, `leavesQty`, `avgPx` and
  state.
- The root-first lock in every command processor that changes an order.
- The `order_events` columns, `OrderEventDto` fields, new event types, and `leg`/`placeQty` on
  `OrderMessage`.
- The simulator's leg filter.
- Tests for each acceptance criterion; knowledge-base updates.

### Out of scope

- **SPEC-0023:**
  - fanning a client cancel or replace out to its children;
  - resolving a client cancel when the last child answers (`CHILD_CXL_REJ`, PCXL on the client with
    open children);
  - `OrderReplaceRequestCmd`.
- **An auto-router or placement policy.** Placement is an explicit `OrderPlaceCmd` from the desk or a
  tool. Nothing places automatically.
- **Manual allocation** (the paper's pending allocation quantity). Fills ripple straight through
  (STP). The parent update is its own task, so manual allocation can replace it later.
- **Rejecting a client order because its children were rejected** ("desk policy"). The client stays
  LIVE.
- **Grouped orders between client and market orders**, and depth beyond two. The model doesn't limit
  depth, but only `CLI` → `MKT` is built and tested.
- **oms-ui:** placing market orders from the UI, or showing trees and `placeQty`. The fields reach
  it through `OrderDto` and `OrderMessage`; screens are a later ticket.
- **Backfilling `root_order_id` on existing `order_events` rows.** They stay null, which means "the
  order's own id": every existing order is its own root.
- **Changing topic keys.** They are already `rootOrderId` (SPEC-0018, SPEC-0019); this ticket only
  makes that id non-null for roots.

## Acceptance Criteria

- **AC-1** — Given an `OrderCreateCmd` with `leg` `CLI`, when it is processed, then:
  - the order is LIVE with `leg` `CLI`, `rootOrderId` = its own `orderId`, `placeQty` 0 and
    `leavesQty` = `orderQty`;
  - its event is `NEW_ORDER` with `root_order_id` set;
  - its `oms_orders` message carries `leg` `CLI`;
  - the exchange simulator sends no command for it.
- **AC-2** — Given an `OrderCreateCmd` without `leg`, when it is processed, then the order is a
  standalone market order: `leg` `MKT`, `rootOrderId` = its own `orderId`, state UNACK. The
  simulator acks and fills it as today, and every existing order-flow test passes unchanged.
  - Given the migration, every pre-existing order has `leg` `MKT` and a non-null `rootOrderId` equal
    to its `orderId`.
- **AC-3** — Given a LIVE `CLI` order C with `orderQty` 1000 and `placeQty` 0, when
  `OrderPlaceCmd(C, 400)` is processed, then, in one transaction:
  - a new order M exists with `leg` `MKT`, `parentOrderId` C, `rootOrderId` C, `orderQty` 400 and
    state UNACK. It has C's side, symbol, security id, account and session, a `clOrdId` unique in
    that session, and C's `ordType`, `price` and `timeInForce` unless the command gave them;
  - C's `placeQty` is 400;
  - C gets a `PLACE` event whose `caused_by_order_id` is M and `caused_by_version` is M's
    `NEW_ORDER` version;
  - both orders are published, keyed by C.

  The command result names M's `orderId`.
- **AC-4** — Given C with `placeQty` 800 of 1000, when `OrderPlaceCmd(C, 300)` is processed, then
  it is refused:
  - REST: 400 Problem+JSON naming the unplaced quantity 200;
  - Kafka: the command log has outcome REFUSED;
  - no order is created, and C's `placeQty` and version are unchanged.

  The same holds for a quantity of 0 or less.
- **AC-5** — Given `OrderPlaceCmd` for an unknown order, a `MKT` order, or a `CLI` order that is not
  LIVE (FILLED, CXL, EXP, CLOSED), when it is processed, then it is refused (404 for unknown, 400 or
  409 per the error framework otherwise), and nothing is created.
  - Given the same `OrderPlaceCmd` delivered twice with the same command id, then exactly one market
    order is created, and C's `placeQty` grows once.
- **AC-6** — Given C (1000) with market orders M1 (400) and M2 (600), when M1 is filled 100 at 170,
  then:
  - M1 has `cumQty` 100 and its execution row; C has no execution row;
  - C has `cumQty` 100, `leavesQty` 900 and `avgPx` 170, with a `PARTIAL_FILL` event caused by M1's
    fill event, in the same transaction;
  - only M1's fill produces an `OrderExecution` message, with `rootOrderId` C and `leg` `MKT`.

  When M2 is then filled 600 at 171 and M1 300 at 172:
  - C has `cumQty` 1000, `leavesQty` 0 and `avgPx` = (100×170 + 600×171 + 300×172) / 1000 = 171.2;
  - C is FILLED, and its last event is `FILL`.
- **AC-7** — Given C with `placeQty` 1000 and M1 (400) in UNACK, when the venue rejects M1
  (`OrderRejectCmd`), then:
  - M1 is REJ;
  - C's `placeQty` is 600 and C stays LIVE, with a `CHILD_REJ` event caused by M1's `REJ` event.
- **AC-8** — Given M1 (400) with `cumQty` 100, when M1 is cancelled (`OrderCancelCmd`, unsolicited
  or after its own cancel request), then:
  - C's `placeQty` drops by 300 (M1's open `leavesQty`);
  - C stays LIVE with `cumQty` unchanged and a `CHILD_CXL` event.

  When a LIVE market order of a tree expires at end of day, C's `placeQty` drops by that child's
  `leavesQty`, with a `CHILD_EXP` event.
- **AC-9** — Given a `CLI` order C:
  - when `ExecutionCreateCmd`, `OrderAcceptCmd`, `OrderRejectCmd`, `OrderCancelCmd` or
    `OrderCancelRejectCmd` addresses C, then it is refused, and C is unchanged;
  - when `OrderCancelRequestCmd` addresses C and no child of C has open quantity, then C is CXL with
    `leavesQty` 0, and no command reaches a venue;
  - when a child has open quantity, then the cancel request is refused, and C and its children are
    unchanged.
- **AC-10** — Given C (1000, `placeQty` 400), when two `OrderPlaceCmd(C, 600)` arrive at once, then
  exactly one succeeds and the other is refused for over-placement. `placeQty` ends at 1000, with
  one more market order.
  - Given two market orders of C filled at once from different threads, then C's `cumQty` is the sum
    of both fills, its event versions are contiguous, and no command fails with a concurrency error.
    The tree's writes are serialised by the root lock, not retried.
- **AC-11** — Given a tree with placements, fills, a reject and a cancel, when
  `GET /api/query/orders/{orderId}/events` is read for C and for M1, then:
  - every event has `rootOrderId` C;
  - every C event caused by a child has `causedByOrderId` and `causedByVersion` naming that child's
    event;
  - replaying C (`OrderReplayService`) gives the stored snapshot at every version;
  - `select … from order_events where root_order_id = C order by id` returns the whole tree's
    history in commit order.
- **AC-12** — Given the exchange simulator, when it consumes an `OrderMessage` in UNACK with `leg`
  `CLI` or without `leg`, then it sends no command. Given `leg` `MKT`, then it acks and fills as
  today.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-contracts, oms-core, oms-exchange-simulator, oms-knowledge-base; consumers built by verify: oms-streaming-service, oms-price-service |
| Contracts (OpenAPI / Avro) | All additive:<br>- **cmd API:** `OrderPlaceCmd` in the discriminator mapping; optional `leg` on the order.<br>- **query API:** `rootOrderId`, `causedByOrderId` and `causedByVersion` on `OrderEventDto`; `PLACE`, `CHILD_REJ`, `CHILD_CXL` and `CHILD_EXP` added to `OrderEventType`.<br>- **Avro:** new `OrderPlaceCmd.avsc`; `leg` on `Order.avsc`; `leg` and `placeQty` on `OrderMessage.avsc`, each optional with default null.<br>New enum values in a response may surprise a strict client: oms-ui shows event types as text |
| Data (tables, migrations) | New changelog:<br>- `order_events`: `root_order_id`, `caused_by_order_id` and `caused_by_version`, nullable, with an index on `root_order_id`;<br>- `orders`: backfill of `leg` `MKT` and `root_order_id` = `order_id` where null.<br>Nothing is lost. The archive replica gets the columns through `ReplicaSchema` at oms-core start (SPEC-0052's ordering note applies) |
| Events / Kafka topics | No new topic. Client orders now publish on `oms_orders` with `leg` `CLI`. Keys unchanged (`rootOrderId`) |
| Consumers (oms-ui, oms-mcp-server, downstream) | **Simulator:** filters on `leg`. **oms-streaming-service:** builds against the new Avro fields; no behaviour change. **oms-ui:** unchanged; it sees new event types and fields. **Default creates:** behave as today, so the load suite, mission control and order entry are unaffected |
| Knowledge base | `domain/concepts/order-grouping.md`, `domain/concepts/order-quantity-calculations.md` (implementation status), `framework/state-machine.md`, `domain/model/order.md` and `order-event.md`, `domain/interfaces/command-api.md`, `message-api.md` and `query-api.md`, `capabilities/order-grouping.md`, `architecture/concepts/target-architecture.md` §10 |

## Open Questions

- [resolved] What does `OrderCreateCmd` create when it names no leg? → assumption: a standalone
  market order, its own root, sent to the venue exactly as today.
  - Client orders are opt-in with `leg` `CLI`.
  - The alternative, every create making a `CLI` order, would stop every order entered in oms-ui
    or by the load tools from reaching the venue until someone places it.
  - Reversible: the default is one line, so the approval decides.
- [resolved] Who places market orders? → assumption: whoever sends `OrderPlaceCmd` (desk tool, REST,
  Kafka). No auto-router in this ticket.
- [resolved] What may a market order differ in from its client order? → assumption: `orderQty`, and
  optionally `ordType`, `price`, `timeInForce` and `exDestination`.
  - Side, instrument, account and session are copied, so a child can never trade something else.
  - Its `clOrdId` is generated, unique within the session.
- [resolved] What does a cancel request on a `CLI` order do before SPEC-0023? → assumption: it
  cancels at once when no child has open quantity; otherwise it is refused, never left pending.
- [resolved] When is a client order REJ? → assumption: never because of its children here. It stays
  LIVE, and the "desk policy" of the review is not built.
- [resolved] Fill allocation mode → assumption: straight-through only. Manual allocation is out of
  scope, and the parent update stays a separate task so it can be swapped.
- [resolved] Pre-existing `order_events` rows → assumption: `root_order_id` stays null (the order's
  own id). Every such order is a standalone root, and a backfill would rewrite and re-replicate the
  whole partitioned log.
- [deferred] Order trees in oms-ui (placing, viewing a tree, `placeQty` columns) → safe to defer:
  the API and messages carry everything. It is a UI ticket after SPEC-0023.
