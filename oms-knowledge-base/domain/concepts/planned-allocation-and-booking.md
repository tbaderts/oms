---
aliases: [domain/concepts/order-grouping, oms-concepts/order-grouping, domain/concepts/block-order-allocation, oms-concepts/block-order-allocation, domain/concepts/booking-integration, oms-concepts/booking-integration, domain/concepts/post-trade-analytics, oms-concepts/post-trade-analytics, domain/concepts/order-model-trading-capacity, oms-concepts/order-model-trading-capacity, architecture/illustrations/order-allocation-diagrams, illustrations/order_allocation_diagrams]
type: Concept Paper
title: "Planned Allocation, Grouping, Booking and Post-Trade Analytics"
description: "Roadmap for what happens around and after execution, not built: grouping client orders into one market order, allocating a block to accounts at an average price, booking trades downstream, and feeding post-trade analytics."
tags: [roadmap, allocation, order-grouping, booking, post-trade, average-price, trading-capacity]
status: draft
updated: "2026-12-28T22:59:45Z"
sources:
  - resource: "repo:oms-contracts/src/main/avro/OrderExecution.avsc"
  - resource: "repo:oms-contracts/src/main/avro/OrderMessage.avsc"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/tree/TreeLock.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/tree/RippleToParentTask.java"
---
# Planned Allocation, Grouping, Booking and Post-Trade Analytics

**Nothing on this page is built.** It records the decisions, rules and open questions for four planned
capabilities. The part that exists today is the [order tree](order-tree.md) with one client order and its market
orders, and the published fills.

| Planned capability | Requirements |
|---|---|
| [Order Grouping](../../capabilities/order-grouping.md) | FR-039, FR-040 |
| [Block Allocation and Average Pricing](../../capabilities/block-allocation.md) | FR-041, FR-042 |
| [Booking Integration](../../capabilities/booking-integration.md) | FR-043, FR-102 |
| [Post-Trade Analytics](../../capabilities/post-trade-analytics.md) | FR-044 |

## Fill distribution and account allocation

"Allocation" means two different things, with two owners.

| | Fill distribution | Account allocation |
|---|---|---|
| Question | Which **order** does this fill belong to? | Which **account** gets how much of an executed order? |
| When | With each fill | After execution, per trade date |
| Changes the order | Yes: `cumQty`, `leavesQty`, `avgPx` | No |
| Owner | The OMS. Built for one client order and its market orders | A post-trade service |

Information flows from the OMS to post-trade as events. Post-trade changes an order only through the command
API. Account allocation stays outside because it needs data that the OMS does not own (settlement
instructions, fees, tax rules) and has a life of its own: instruction, confirmation, booking, settlement.

## Grouping client orders into one market order

The desk combines several client orders, for example from a portfolio rebalancing, into one market order
(aggregation, or a bulk order). Requirement FR-039:

- **Members** are at least two LIVE client orders with the same instrument, side, order type and price, with
  nothing placed yet, and in no other group.
- **The grouped quantity** is the sum of the members' quantities.
- **A member takes no cancel or replace of its own** while it is grouped. The group is cancelled or dissolved
  first.
- **Cancelling the group** cancels the open quantity in the market. Members keep what they were given.

Requirement FR-040, sharing out the fills:

- Each fill is shared pro rata to the members' quantities, with the remainder rule below.
- The shares of a fill add up to exactly the fill.
- Every member reports the group's average price.
- The method and any tie-break are recorded, so that the split can be explained later.

## What blocks grouping today

A tree has one root, and the root is the lock and the Kafka key of the whole tree. A market order with several
client orders above it has no single root. Before grouping can be built, a decision is needed on:

- what `parentOrderId` and `rootOrderId` of the market order and of the members name;
- what is locked, in which order, when a fill changes many client orders;
- which partition the members' messages go to, since a root never changes after creation.

One option is a grouped order as the root of a tree with the members and the market order below it. The members
are roots already when they join, so this option breaks the rule that the root never changes.

## Allocating a block to accounts

An institutional client sends one block order for many of its own accounts, before or after telling the broker
the split. Requirement FR-041:

- **The unit of allocation is one order and one trade date.** Fills of different days settle on different
  days.
- **The split comes from the client's instruction.** The quantities must add up to the executed quantity, and
  the accounts must be known.
- **Partial fills use the same method as full fills**, pro rata by default.
- **Each allocation is recorded** with method, inputs, result, and who amended it and why.
- **A bust or correction** after allocation amends the allocation; it is never ignored.

Requirement FR-042, the average price:

- **Every account in the block gets the same average price** for the trade date.
- The OMS owns quantity, notional and average price. Post-trade uses them and does not recalculate.
- Post-trade owns the precision of the confirmed price and the rounding residual. Example: 9,000 shares for
  901,400.00 average 100.155555…; at 100.1556 the accounts pay 901,400.40, so 0.40 is left to assign.

Missing in the OMS: a signal that an order is done for the day, the average price per trade date
(`dayAvgPx` exists on the `Execution` entity and is never set), and allocation instructions on the order.

## Remainder of a pro rata split

A pro rata split rarely gives whole shares. The remainder goes to the largest fraction (the
**largest-remainder method**), with a recorded tie-break. It never goes to "the last member" or to the largest
account, because the same one would win every time.

Example: 7,777 executed for accounts that asked for 5,000, 3,000 and 2,000.

| Account | Exact share | Rounded down | Fraction | Result |
|---|---|---|---|---|
| A | 3,888.5 | 3,888 | 0.5 | 3,889 |
| B | 2,333.1 | 2,333 | 0.1 | 2,333 |
| C | 1,555.4 | 1,555 | 0.4 | 1,555 |

## Booking trades downstream

The downstream booking system (back office) is called synchronously and cannot read Kafka. A booking service
outside the OMS consumes the fills and calls it. Requirement FR-043:

- **Source:** `oms_order_executions`. One record holds the fill, the order as of the fill, and `tradeDate`.
  Deduplicate on `(orderId, execId, orderVersion)`.
- **Action by ExecType:** `F` books a new trade, `H` cancels a booking, `G` replaces the booking that
  `execRefId` names.
- **Reference:** deterministic, from the OMS ids, so that a retry repeats the same reference.
- **Transient failure:** retried with backoff, without a limit during an outage. **Business reject:** stops,
  alerts, and waits for a person.
- **Unknown outcome** (a timeout after sending): look the booking up by reference before sending again.
- **Isolation:** one stuck booking does not block other orders, and never the OMS.
- **Visibility:** each booking shows its status, attempts and last error. A person can resend, skip, or mark it
  as booked.
- **Reconciliation:** once per trade date, bookings are compared with the OMS's fills.

**Booking state lives outside oms-core.** In the OMS it would tie the trading path to the availability of the
back office. The runtime of the service (its own tables or a workflow engine) is not decided.

**Client side of a trade.** Fills are stored and published only for the market order. Bookings for the
client's side must be derived from the client order's events on `oms_orders`.

## Post-trade analytics feed

Reports and analysis run on a separate platform, fed by OMS events. Requirement FR-044:

- **The OMS publishes facts, not reports.** It does not know the uses.
- **Consumers never read the OMS database.** If a field is missing, the contract is extended.
- **A correction is a new event.** It never overwrites a fill.
- **Consumers are idempotent** by the order version in every message.

| Use | Needs |
|---|---|
| Transaction reporting to a regulator | Every fill with its order, and corrections as amendments |
| Record keeping | The full event history of an order, for years |
| Best execution evidence and transaction cost analysis (TCA) | Fills and timestamps, joined with market data. TCA is bought, not built |
| Reconciliation | Fills matched with broker and venue confirmations |
| Operational metrics | Order events and SLA timestamps |

Missing in the OMS: publishing events again from the event log for a chosen period, and tags in the Avro
schemas that mark fields which identify a client.

## Trading capacity and booking legs

Trading capacity says in which role the firm trades: as **agent** for the client's account, as **principal**
from its own book, or as **riskless principal** in between. It decides who is booked against whom, not the shape
of the order tree.

- **Agency:** the client order is filled by its market orders, at the market price. Built.
- **Riskless principal:** the same tree, with a markup on the client's price. Not built.
- **Principal:** the client order is filled from the firm's own book. A hedge is a separate order of the firm
  and never a child of the client order. Not built.

Also not built: a different account on each leg. A placed market order copies the client's account, so there is
no omnibus account. With one, market and client fills must net to zero per instrument and trade date.

## Open questions

- Which order is the root of a group, and how is it locked? See
  [What blocks grouping today](#what-blocks-grouping-today).
- Does the booking system accept our reference as an idempotency key, or offer a lookup by it? Without either,
  duplicate bookings after a timeout cannot be ruled out.
- Is the post-trade allocation service built, or does an existing system do it?
- Who decides the allocation policy, the price precision and who bears the rounding residual?
