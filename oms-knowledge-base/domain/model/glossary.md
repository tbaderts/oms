---
aliases: [domain/glossary]
type: Glossary
title: "Glossary"
description: "What the terms of the OMS mean, with the everyday and industry words for them: client and market order, fill, bust, whack, replace, leaves quantity, pending cancel, exposure, outbox, replay and more."
tags: [glossary, terms, synonyms, fix]
status: stable
updated: "2026-12-31T08:37:48Z"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-contracts/src/main/avro/State.avsc"
  - resource: "repo:oms-contracts/src/main/avro/Order.avsc"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/LifecycleAction.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/common/model/Order.java"
---
# Glossary

Each term has its own heading, with other words for it in brackets. A definition is short and links to the page that
owns the topic.

## Order and order tree terms

### Account

Who an order is for (FIX 1). It must be an active row of the `account` table when the order is created, and it must
have pre-trade limits. A user sees only the orders of the accounts in their access token. See [Reference
Data](reference-data.md).

### Client order (parent order, leg CLI)

The client's instruction with its total quantity. It is never sent to a venue; the desk works it by placing market
orders from it. It is the root of an order tree. See [Order Tree Handling](../concepts/order-tree.md).

### clOrdId (client order id)

The client's own id for an order (FIX 11), unique within its session. Sending the same one again is refused as a
duplicate, so a client can safely retry. See
[FR-004](../../capabilities/functional-requirements/FR-004-reject-duplicate-client-order-id.md).

### Fan-out

Passing a cancel request, or the new price of a replace request, from a client order to its open market orders (a
price only to LIMIT and STOP_LIMIT ones). The last answer of the venue resolves the client's request. See [Order
Tree Handling](../concepts/order-tree.md#cancelling-a-client-order).

### Instrument (security, symbol)

What an order trades, such as a stock or an ETF, named by `symbol`. It must be an active row of the `instrument`
table when the order is created, or the order is refused as an unknown instrument. See [Reference
Data](reference-data.md).

### Leg

Which side of the desk an order is on: `CLI` for a client order, `MKT` for a market order. A create without a leg
gives a market order. The leg decides which state machine an order runs, see [Order State](order-state.md).

### Market order (child order, slice, leg MKT)

An order that a venue works. It is placed from a client order, or stands alone when it was created without one. Not
the same as an order of type MARKET, which is an order without a limit price. See [Order Tree
Handling](../concepts/order-tree.md).

### Order tree (parent and child orders)

A client order and the market orders placed from it. `parentOrderId` names the client order and `rootOrderId` names
the top of the tree. Depth is two. See [Order Tree Handling](../concepts/order-tree.md).

### Placement (working an order, slicing)

Sending part of a client order to the market as a new market order, with `OrderPlaceCmd`. The placed quantity must
fit into what is not placed yet. See [Order Tree Handling](../concepts/order-tree.md#placing-a-market-order).

### Root order

The order at the top of a tree; a standalone order is its own root. Its row is the lock of the whole tree and its
id is the Kafka key, so all changes and messages of a tree stay in order. See [Order Tree
Handling](../concepts/order-tree.md#locking-a-tree).

### Trade blotter

The live table of orders and executions in the UI, where traders and operations follow their orders. It reads
history from the query API and updates over a stream. See [Real-Time
Streaming](../../capabilities/real-time-streaming.md).

### Venue (exchange, market, broker)

Where a market order is sent and traded. Today the only one is the [exchange
simulator](../../architecture/context/exchange-simulator.md), which acknowledges, fills, rejects and cancels
orders. There is no connection to a real market.

## Quantity and price terms

### avgPx (average price)

The average price of an order's fills, weighted by quantity (FIX 6): `notional` divided by `cumQty`, with 8
decimals. Fills that were busted do not count; a client order averages the fills of its market orders. See [Order
Quantities](order-quantities.md).

### cumQty (executed or filled quantity)

The quantity executed so far (FIX 14): the sum of the fills that still count. A bust lowers it. A cancel or reject
does not change it, because what traded stays traded. See [Order Quantities](order-quantities.md).

### leavesQty (open or remaining quantity)

The quantity still open for execution (FIX 151): `orderQty` minus `cumQty` while the order works, and 0 when it is
finished. An order whose open quantity reaches 0 through fills is FILLED. See [Order
Quantities](order-quantities.md).

### Open exposure

The value an account has at risk in open orders: the sum of `leavesQty` × check price, buys and sells added. An
order tree counts once, through its client order. See
[FR-057](../../capabilities/functional-requirements/FR-057-enforce-pre-trade-limits.md).

### Order notional (order value)

The value of an order for the pre-trade limits: `orderQty` × check price. The check price is the limit price, the
stop price, or the reference price for a MARKET or MARKET_ON_CLOSE order. See
[FR-057](../../capabilities/functional-requirements/FR-057-enforce-pre-trade-limits.md).

### orderQty (order quantity)

The total quantity that the client asked to buy or sell (FIX 38). Only a replace changes it, and never to less than
what is already executed. See [Order Quantities](order-quantities.md) for how the other quantities follow from it.

### placeQty (placed quantity)

On a client order, the quantity given to its market orders: what they filled plus what they still have open. The
rest is unplaced and can still be sent to the market. See [Order Tree
Handling](../concepts/order-tree.md#quantities-across-the-tree).

### Pre-trade limits (risk limits, fat-finger check)

Limits per account that a new order must respect: order quantity, order notional and open exposure. An order beyond
one is refused before anything is stored. See
[FR-057](../../capabilities/functional-requirements/FR-057-enforce-pre-trade-limits.md).

### Reference price

The last price from the price service that values a MARKET or MARKET_ON_CLOSE order for the pre-trade
limits. It is stored on the order as `referencePx`. Without one, the order is refused. See
[FR-057](../../capabilities/functional-requirements/FR-057-enforce-pre-trade-limits.md).

## Lifecycle terms

### Ack (acknowledgement)

The venue's confirmation that it accepted an order, sent as `OrderAcceptCmd` (FIX ExecType 0). It moves the order
from UNACK to LIVE. See [Order Acceptance](../../capabilities/order-acceptance.md).

### Cancel request

A client's request to cancel the open quantity (FIX 35=F). The order is cancelled only when the venue confirms, so
fills can still arrive until then. See [Order Cancellation](../../capabilities/order-cancellation.md).

### Cancel state: PCXL and PMOD (pending cancel, pending replace)

A second state that shows where a cancel or replace request stands. PCXL means that a cancel waits for the venue's
answer, PMOD that a replace does. CXL and REJ are the answers; a confirmed replace clears it. See
[Order State](order-state.md#cancel-states).

### Lifecycle action

A change to an existing order other than a fill: accept, reject, cancel, expire, close, or a cancel or replace
request and its answer. Each is a value of `LifecycleAction`. See [Order State](order-state.md#lifecycle-actions).

### Notice

A message that the OMS records on an order, such as an expiry or a refusal with its reason. A later request
never clears one, and they are separate from the client's own `text`. See [Order](order.md#notices-spec-0094).

### Replace (amend, modify, change an order)

Changing the quantity or price of a working order (FIX 35=G). A market order asks the venue and waits; a client
order takes a new quantity at once. See [Order Replace](../../capabilities/order-replace.md).

### SLA checkpoint

A timestamp on an order for measuring latency on the OMS clock: received, acknowledged, sent to the market,
acknowledged by the market. See [Order SLA Monitoring](../../capabilities/order-sla-monitoring.md).

### State

Where an order is in its life: NEW, UNACK, LIVE, FILLED, CXL, REJ, EXP or CLOSED. Only CLOSED is terminal. See
[Order State](order-state.md) for the meaning of each and [Order Lifecycle](../concepts/order-lifecycle.md) for the
transitions.

### Time in force (DAY, GTD, IOC, FOK, GTC)

How long an order stays valid (FIX 59). DAY ends with the trading session, GTD (good till date) at the client's
`expireTime`. IOC (immediate or cancel) trades what it can at once, FOK (fill or kill) all or nothing. GTC (good
till cancel) is refused. See [Order Expiry and Close](../../capabilities/order-expiry-and-close.md).

### UNACK (pending new)

The state of a market order that was sent but not yet acknowledged by the venue. It cannot be filled yet, and a
cancel request for it is refused, unless it comes from its client order. See [Order State](order-state.md).

## Execution and post-trade terms

### Allocation

Splitting an executed quantity over accounts at one average price, after the trade. Planned, not built. Sharing
fills between orders is a different thing, called fill distribution. See [Planned Allocation and
Booking](../concepts/planned-allocation-and-booking.md).

### Booking (settlement, back office)

Recording executed trades in the downstream system that settles them. Planned, not built: the OMS publishes the
fills that a booking service would need. See [Planned Allocation and
Booking](../concepts/planned-allocation-and-booking.md#booking-trades-downstream).

### Bust (trade break, undo a trade)

Cancelling a trade after it was executed, decided by the venue or the counterparty. The fill no longer counts, and
a filled order can become LIVE again. See [Execution
Reporting](../concepts/execution-reporting.md#bust-whack-and-correction-compared).

### ExecType

The kind of execution report a venue sends (FIX 150): new, trade, cancelled, rejected, expired, trade cancel, trade
correct. Each maps to one OMS command. See [Execution
Reporting](../concepts/execution-reporting.md#fix-execution-report-to-oms-command).

### Execution (fill, trade)

A venue's report that part or all of an order traded, with a quantity and a price. It is identified by order id and
`execId`, so the same fill is never applied twice. See [Execution](execution.md).

### Straight-through processing (STP)

Handling an order from entry to execution without a manual step. A standalone market order works this way. A client
order does not: placing market orders from it is a command that someone has to send.

### Trade correction

Changing the quantity or price of an executed trade. The original fill is marked `CORRECTED` and a new execution
with its own `execId` takes its place. See [Execution
Reporting](../concepts/execution-reporting.md#bust-whack-and-correction-compared).

### Whack (manual trade cancel)

The same effect as a bust, but decided by the firm's own desk, for example after a compliance finding. It has its
own command and event, so the log shows who decided. See [Execution
Reporting](../concepts/execution-reporting.md#bust-whack-and-correction-compared).

## Architecture terms

### Aggregate

The unit that changes as a whole and has its own version: here one order with its events. A command may change
several orders of one tree, each with its own event. See [Event
Sourcing](../../architecture/concepts/event-sourcing.md).

### Command

A request to change something, sent to the command API or the `commands` topic, for example `OrderCreateCmd`. The
OMS applies it completely or refuses it with a reason. See [Command API](../interfaces/command-api.md).

### CQRS (separate commands and queries)

Command Query Responsibility Segregation: changes go through commands, and reads go through a separate query API
that never changes anything. A read can use another database than the write. See [CQRS](../../framework/cqrs.md).

### Dead-letter topic (DLT)

The Kafka topic for a record that could not be processed, for example `commands.oms-core.DLT` for commands. An
operator inspects it, removes the cause and sends it again (redrive). See [Kafka
Messaging](../../architecture/patterns/kafka-messaging.md).

### Idempotence (safe retry, duplicate handling)

Sending the same command or fill twice has the effect of sending it once. Commands are recognised by `commandId`,
new orders by `clOrdId`, fills by `execId`. See [Idempotence](../../architecture/concepts/idempotence.md).

### Order event (event log, history of an order)

The record of one change to an order: command, resulting state and a snapshot. Events are only added, never
changed, so they are the full history and audit trail. See [Order Event](order-event.md).

### Outbox (transactional outbox)

A table that holds the messages for Kafka. A message is stored in the same transaction as the change and is
published afterwards, so neither can exist without the other. See [Outbox Message](outbox-message.md).

### Projection (read model)

A table built from the changes of orders for one kind of question. The OMS has none: queries read the tables that
the commands write. The outbox type `PROJECTION` names messages that carry their own content
([Outbox Message](outbox-message.md#messages-with-their-own-payload)).

### Replay

Rebuilding the state of an order from its event log, now or as of an earlier version. It is used to check the
stored orders and to answer what was known at a point in time. See [Event
Sourcing](../../architecture/concepts/event-sourcing.md).

### Version (order version, optimistic locking)

The version of an order: 1 after creation, plus 1 with each event. Each version is written only once, so no update
is lost. A command that names an `expectedOrderVersion` is refused when the order has moved on; without one, it
applies to the current version. The order and its events call it `version`; everything else that refers to it calls
it `orderVersion` ([ADR-009](../../architecture/decisions/ADR-009-order-version-naming.md)). See
[Order](order.md#version-and-uniqueness).

### Event id

`eventId`, the id of one row of the event log. All Kafka messages caused by one event carry it, so it leads from a
message to its event. It identifies the event and not the message, and it is no version: it has gaps. See
[Order sequence](../interfaces/message-api.md#order-sequence).
