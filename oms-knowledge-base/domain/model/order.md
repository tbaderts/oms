---
aliases: [domain/order, domain/model/domain-model, oms-framework/domain-model_spec]
type: Domain Concept
title: "Order"
description: "The fields of the Order entity with their FIX tags: identity, instrument, price, quantities, state, notices and timestamps, plus its version, database ids and the mapping to commands, messages and DTOs."
tags: [order, entity, aggregate, mapstruct, fix]
status: stable
updated: "2026-12-31T08:37:48Z"
entity: "Order"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/common/model/Order.java"
  - resource: "repo:oms-core/src/main/resources/db/changelog/001-initial-schema.yaml"
  - resource: "repo:oms-core/src/main/resources/db/changelog/002-order-idempotency-constraint.yaml"
  - resource: "repo:oms-core/src/main/resources/db/changelog/037-orders-parent-order-id-index.yaml"
  - resource: "repo:oms-contracts/src/main/avro/Order.avsc"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/mapper/OrderMapper.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/notice/OrderNotices.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/common/util/OrderIds.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/model/EntityEqualityTest.java"
relations:
  specifies: [/capabilities/order-capture.md, /capabilities/order-sla-monitoring.md]
---
# Order

An order is an instruction to buy or sell a quantity of an instrument. It is the aggregate root of
the OMS: every command about trading targets one order, and every change of an order is recorded as an
[order event](order-event.md). JPA entity `org.omslab.common.model.Order`, table `orders`.

## Identifiers of an order

| Field | FIX tag | Meaning |
|---|---|---|
| `orderId` | 37 | Assigned by the OMS unless the create carries one: a 26-character ULID (`OrderIds`). Older orders have `ORD-<uuid>`, so treat it as an opaque string |
| `sessionId`, `clOrdId` | none, 11 | The client's session and its id for the order, unique together |
| `origClOrdId` | 41 | Stored as sent; a replace does not use it |
| `parentOrderId`, `rootOrderId` | none | Place in the [order tree](../concepts/order-tree.md); a root names itself as root |
| `leg` | none | `CLI` client order or `MKT` market order; MKT when a create gives none |
| `account` | 1 | Who the order is for; must be an active account of the [reference data](reference-data.md) |

A placed market order has the client's `clOrdId` plus `-n`.

The market orders of a client order are found by `parentOrderId`, through the index `idx_orders_parent_order_id`
(changelog 037). It holds only orders that have a parent. Placements, cancels and replaces search this way while the
tree is locked, so the time of the search must not depend on the size of the table.

## Instrument fields

| Field | FIX tag |
|---|---|
| `symbol` (must be an active instrument of the [reference data](reference-data.md)) | 55 |
| `securityId`, `securityIdSource` | 48, 22 |
| `securityType`, `securityDesc`, `securityExchange` | 167, 107, 207 |
| `maturityMonthYear`, `strikePrice`, `putOrCall`, `underlyingSecurityType` | 200, 202, 201, 310 |

There is one `Order` for all asset classes, with no subclass per class.

## Price, type and time in force

| Field | FIX tag | Meaning |
|---|---|---|
| `side`, `ordType`, `price`, `stopPx`, `priceType` | 54, 40, 44, 99, 423 | What to trade and at which price |
| `timeInForce` | 59 | GOOD_TILL_CANCEL is refused |
| `expireTime` | 126 | When the order may be expired; set on every new order from its time in force ([Order Expiry and Close](../../capabilities/order-expiry-and-close.md)) |
| `execInst`, `handlInst`, `positionEffect` | 18, 21, 77 | Stored and passed on |
| `exDestination`, `settlCurrency` | 100, 120 | Venue, currency |
| `referencePx` | none | Price that valued a MARKET or MARKET_ON_CLOSE order for the [pre-trade limits](../../capabilities/functional-requirements/FR-057-enforce-pre-trade-limits.md); set by the OMS only |

## Quantity, state and text fields

| Field | FIX tag | Meaning |
|---|---|---|
| `orderQty`, `cumQty`, `leavesQty`, `avgPx`, `placeQty`, `notional`, `allocQty` | 38, 14, 151, 6 | See [Order Quantities](order-quantities.md) |
| `cashOrderQty` | 152 | Quantity in cash, stored as sent |
| `state`, `cancelState` | none | See [Order State](order-state.md) |
| `pendingOrderQty`, `pendingPrice` | none | What a pending replace asks for. Cleared by the venue's answer to it, but not by a cancel request, cancel or expiry that comes first |
| `text` | 58 | The client's free text; the OMS never changes it |
| `rejectReason` | 58 of the venue | The latest refusal; cleared by a new cancel or replace request, but not by a replace that a client order applies at once |
| `notices` | none | See [Notices](#notices-spec-0094) |

## Time fields

| Field | FIX tag | Meaning |
|---|---|---|
| `sendingTime` | 52 | The sender's clock; the time of the create on the OMS clock when the sender gives none |
| `transactTime` | 60 | Time of the latest change, except that a fill does not move it on the market order |
| `orderReceivedTime`, `ackTime`, `marketSendTime`, `marketAckTime` | 770 (TrdRegTimestamps) | Checkpoints on the OMS clock ([Order SLA Monitoring](../../capabilities/order-sla-monitoring.md)) |

## Version and uniqueness

- **`version`** is the version of the order's latest event: 1 after creation, 0 before. `OrderEventAppender` takes
  the next one with every event. `OrderMessage` and the APIs call it `version` too; an execution, a command result
  or an outbox row, which refer to the order, call it `orderVersion`.
- **It is also the optimistic lock.** The unique key `(order_id, version)` of the event log lets only one of two
  writers commit ([NFR-002](../../capabilities/non-functional-requirements/NFR-002-optimistic-concurrency.md)).
  So every write of an order must append an event.
- **One order per client id.** The unique key `uq_orders_session_cl_ord_id` on `(session_id, cl_ord_id)` refuses a
  second create ([FR-004](../../capabilities/functional-requirements/FR-004-reject-duplicate-client-order-id.md)).
- **`order_id` has no unique key.** A create that brings the `orderId` of a stored order fails only on event version 1,
  as a concurrency failure: 409 `retryable` over REST, although a retry cannot succeed. Over Kafka it is retried
  without end and blocks its partition. Found in the code, not tested.

## Database ids are not in commit order

`Order` and `Execution` draw their `id` in blocks of 50 from a
sequence (`allocationSize = 50`, Hibernate's pooled-lo optimizer), to save a database call per row. With several
instances the blocks interleave. Order by `(orderId, version)` or by time where order matters, not by `id`.
`OrderEvent`, `OutboxMessage` and `CommandLogEntry` take ids one by one; those of `OrderEvent` rise in commit order
[within an order tree](../../architecture/concepts/event-sourcing.md#version-and-event-id). A sequence's increment and the
annotation change together.

## Mapping between order models

The entity is separate from the generated models, and MapStruct mappers in `org.omslab.core.mapper` convert
between them.

| Mapper | From | To |
|---|---|---|
| `OrderMapper` | Command model of a new order | Entity |
| `OrderMessageMapper` (written by hand) | Entity | Avro `OrderMessage` |
| `QueryOrderDtoMapper` | Entity | `OrderDto` of the query API |

`OrderMapper` ignores every field that only the OMS may set: state, derived quantities, version,
notices, `referencePx` and the SLA checkpoints. A client cannot send them. A new entity field needs a decision in
each mapper ([Contract-first Code Generation](../../architecture/patterns/contract-first-codegen.md)).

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
  `rejectReason` still holds only the latest refusal and can be cleared, see
  [Quantity, state and text fields](#quantity-state-and-text-fields).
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
