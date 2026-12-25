---
aliases: [domain/order]
type: Domain Concept
title: "Order"
description: "The order aggregate: identity, instrument, economics, quantities, state and SLA timestamps, persisted in the orders table."
tags: [order, entity, aggregate]
status: draft
updated: "2026-12-24T18:30:00Z"
entity: "Order"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/example/common/model/Order.java"
  - resource: "repo:oms-core/src/main/resources/db/changelog/001-initial-schema.yaml"
  - resource: "repo:oms-core/src/main/resources/db/changelog/002-order-idempotency-constraint.yaml"
  - resource: "repo:oms-contracts/src/main/avro/Order.avsc"
  - resource: "repo:oms-core/src/test/java/org/example/oms/model/EntityEqualityTest.java"
---
# Order

An order is an instruction to buy or sell a quantity of an instrument. It is the aggregate root of
the OMS: every command targets one order, and every state change of an order is recorded as an
[order event](order-event.md).

## Persistence

- Table `orders`, JPA entity `org.example.common.model.Order`. The Avro record `Order.avsc`
  (used inside `OrderCreateCmd`) carries only what a client sends: identity, instrument and
  economics, and since SPEC-0022 an optional `leg`. State, cancel state, `txNr`, `transactTime`, `cumQty`/`leavesQty`, `placeQty`, `avgPx`,
  `rejectReason` and the SLA checkpoints are entity-only; the published view is `OrderMessage`.
- **Version and optimistic locking**: `txNr` is the version of the order's latest event in
  `order_events`, 0 before the first. It is 1 after creation and equals `eventId`/`orderVersion`
  on Kafka and `eventVersion` in the Query API (SPEC-0027). `OrderEventAppender` sets it: it takes
  `txNr + 1` for the next event and appends that event in the same transaction. The event log's
  unique `(order_id, version)` is the optimistic lock. Two commands that read the same version both
  try to append the next one; only one commits, and the other fails with an optimistic-lock
  exception instead of overwriting (see
  [NFR-002](../../capabilities/non-functional-requirements/NFR-002-optimistic-concurrency.md)). Every write of an
  order must therefore append an event. Upgrading to this version: stop every instance of the old
  code before the migration (`010-unify-order-version`) runs. An old instance would keep creating
  orders at `txNr` 0 with event 1, which the new code could never append to.
- **Idempotent creation**: unique constraint `uq_orders_session_cl_ord_id` on
  `(session_id, cl_ord_id)`; a second create with the same client order id in the same session
  is refused (see [FR-004](../../capabilities/functional-requirements/FR-004-reject-duplicate-client-order-id.md)).
  A market order placed from a client order has the client's `clOrdId` plus `-n` (SPEC-0022).
- **Trees** (SPEC-0022): a market order placed from a client order names it as `parentOrderId` and
  `rootOrderId`. Every command on a tree member locks the root's row first (`TreeLock`). Changelog
  023 backfilled `leg` MKT, `rootOrderId` = `orderId` and `avgPx` on orders stored before.

## Fields

| Group | Fields |
|---|---|
| Identity | `orderId` (assigned by the OMS unless the create carries one: a 26-character ULID since SPEC-0087, Crockford base32, upper case, no prefix, monotonic per instance and so roughly time-ordered; orders created before keep their `ORD-<uuid>` ids, so treat it as an opaque string; `OrderIds`), `parentOrderId`, `rootOrderId` (its own id for a root, since SPEC-0022), `sessionId`, `clOrdId`, `origClOrdId`, `account`, `leg` (`CLI` client order / `MKT` market order, MKT when a create gives none; SPEC-0022) |
| Instrument | `symbol` (must name an active row of the [instrument reference data](reference-data.md) at creation, as `account` must name an active account; SPEC-0102), `securityId`, `securityIdSource`, `securityExchange`, `securityDesc`, `securityType`, `maturityMonthYear`, `strikePrice`, `putOrCall`, `underlyingSecurityType` |
| Economics | `side`, `ordType`, `price`, `stopPx`, `priceType`, `timeInForce` (GOOD_TILL_CANCEL is refused, SPEC-0093), `expireTime` (when the order may be expired: set on every order from its time in force, SPEC-0089; for DAY and session-bound orders the end of the next trading session of the order's venue — `exDestination`, else `securityExchange`, else the default venue — SPEC-0104; an open order without one is due at once, SPEC-0093; see [Order Expiry and Close](../../capabilities/order-expiry-and-close.md)), `execInst`, `handlInst`, `positionEffect`, `settlCurrency`, `exDestination` |
| Quantities | `orderQty`, `cashOrderQty`, `cumQty`, `leavesQty`, `placeQty` (a client order's quantity placed through its market orders), `allocQty` (not maintained), `avgPx` (fill-weighted, on every filled order since SPEC-0022), `notional` (the running sum of `lastQty` × `lastPx` over the applied fills, `NUMERIC(38,16)`, from which `avgPx` is derived; in no message and no API model, but listed in the `changes` of an event, and so in the order history of oms-ui, SPEC-0143) — see [Order Quantities](order-quantities.md) |
| State | `state`, `cancelState` — see [Order State](order-state.md); `pendingOrderQty`, `pendingPrice`: the values a pending replace asks for, set while cancelState is PMOD and cleared when it is answered (SPEC-0023, changelog 024) |
| Valuation | `referencePx`: the price service's last that valued a MARKET order at creation for the [pre-trade limits](../../capabilities/functional-requirements/FR-057-enforce-pre-trade-limits.md); null for priced orders and for MARKET orders created before SPEC-0103 (changelog 028). Set by the OMS only, never by a client; in the event snapshot as an additive field (no upcast step) |
| Text | `text` (client free text, never changed by the OMS), `rejectReason` (latest refusal, cleared by a new request), `notices` (see below) |
| Time | `sendingTime` (FIX 52, counterparty clock), `transactTime` (FIX 60, time of the latest business event), SLA checkpoints `orderReceivedTime`, `ackTime`, `marketSendTime`, `marketAckTime` (see [Order SLA Monitoring](../../capabilities/order-sla-monitoring.md)) |

Field semantics follow FIX 4.4/5.0; the detailed field-by-field specification is in
[Domain Model Organization](domain-model.md).

## Notices (SPEC-0094)

`notices` is what the OMS records about an order, kept apart from the client's `text`. It is a list,
oldest first, stored as one `jsonb` column (`orders.notices`, changelog 026). It appears in the event
snapshots, on `OrderMessage` and in the query API's `OrderDto`, and it is an empty list when there is
nothing.

- **A notice** has a `type`, a `severity` (`INFO`, `WARNING` or `ERROR`), a `text` (at most 255
  characters) and a `time`.
- **The type is a free code**, so a new kind needs no contract change. The OMS writes these:

  | type | severity | written when | text |
  |---|---|---|---|
  | `EXPIRY` | INFO | the order expires: the OMS's expiry poll, end of day, or the venue | the expiry reason, e.g. "DAY order expired at end of day"; "Order expired" when none is given |
  | `VENUE_REJECT` | ERROR | the venue rejects the order | the venue's reason, or "Order rejected" |
  | `CANCEL_REJECT` | WARNING | a cancel request is refused, by the venue or, for a client order, by the OMS | the reason, or "Cancel rejected" |
  | `REPLACE_REJECT` | WARNING | a replace request is refused, by the venue or, for a client order, by the OMS | the reason, or "Replace rejected" |

- **Notices are only appended.** A later request never clears one, so the order keeps every refusal.
  `rejectReason` still holds only the latest refusal and is cleared by a new cancel or replace
  request.
- **At most 50 per order**; the oldest go first.
- **Who writes them:** `LifecycleAction` names the notice of each action, `ApplyLifecycleActionTask`
  appends it, and `PendingRequestResolver` appends the refusals it resolves for a client order (all
  through `OrderNotices`).
- **Not searchable:** the query metamodel marks `notices` as neither sortable nor filterable. oms-ui
  shows the latest text in a Notices column and every notice in the order detail panel.

## Related

- [Order Capture](../../capabilities/order-capture.md), [Order Acceptance](../../capabilities/order-acceptance.md),
  [Order Cancellation](../../capabilities/order-cancellation.md), [Order Rejection](../../capabilities/order-rejection.md)
- [Execution](execution.md), [Order Event](order-event.md), [Glossary](glossary.md)
