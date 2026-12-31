# Proposal — SPEC-0190: Give the order version one name everywhere

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

Each change to an order gets the next number: 1, 2, 3 and so on. That one number has six names: `txNr` on the order,
`version` on its event, `aggregateVersion` in the outbox, `eventId` in `OrderMessage`, `orderVersion` on executions, and
`eventVersion` in the APIs. The query API even returns it twice on one order, and the stream sends it again as
`sequenceNumber`.

The names also mislead:

- **`eventId` is not the id of an event.** It is unique only within one order. A consumer cannot name the event behind a
  message with one value.
- **`orderVersion` on an execution means two things.** In the stored execution and the query API it is the change that
  applied the fill, also after a bust. In the Kafka message it is the change being published. The streaming service
  needs special handling for this.
- **`aggregateId` and `aggregateVersion` in the outbox belong to different orders.** The first is the Kafka key, which is
  the root order; the second is the version of the order itself.
- **`version` on a command is the version of the API**, next to `expectedVersion`, which is the version of the order.

SPEC-0088 documented the names and deferred renaming, because it breaks contracts. The maintainer has now decided to
accept that: this is a development environment, all consumers are in this repository, and existing data can be dropped.
Every consumer written later makes the cleanup more expensive.

## What Changes

### The rule

- An order and its events call the order's version **`version`**.
- Everything that refers to an order's version calls it **`orderVersion`**, as `orderId` refers to an order's `id`. A
  prefix names a special role.
- **`eventId`** is the id of one row in `order_events`, and nothing else.

Database columns follow the same names in snake case.

### Renamed fields

All of these are **BREAKING** for oms-ui, the streaming service, the exchange simulator and mission-control, which are
changed in this ticket.

| Today | Where | New name |
|---|---|---|
| `txNr` | order, its snapshot, query API | `version` |
| `eventVersion` | order in the query API | removed; it repeats `version` |
| `eventId` | `OrderMessage`, order updates on the stream | `version` |
| `sequenceNumber` | orders and executions on the stream | removed; it repeats the version |
| `aggregateVersion` | outbox, admin API | `orderVersion` |
| `aggregateId` | outbox | `messageKey` |
| `eventVersion` | command result, command log | `orderVersion` |
| `expectedVersion` | commands | `expectedOrderVersion` |
| `causedByVersion` | order event | `causedByOrderVersion` |
| `bustedAtVersion` | execution | `reversedAtOrderVersion` |
| `version` | commands (the API version) | `apiVersion` |
| `transaction` | order event (the command) | `command` |

### Executions

An execution has no version of its own. A fill, bust or correction always changes the order too, so the order's version
already numbers every change to an execution. Three fields say which:

| Field | Meaning |
|---|---|
| `orderVersion` | The order's version at the latest change to this execution. Same meaning in the table, the API and Kafka |
| `appliedAtOrderVersion` | The version at which the fill was applied; it never changes |
| `reversedAtOrderVersion` | The version from which the fill no longer counts; empty while it does |

### A real event id

- **BREAKING:** `OrderMessage`, `Execution` and `OrderExecution` carry `eventId`, the id of the `order_events` row that
  caused the message. All messages caused by one event carry the same value.
- The database numbers events one at a time, so within one order tree the ids rise in commit order on any number of
  instances.
- The order history in the query API shows the `eventId` of each event.
- `causationId` holds the `eventId` of the event that caused the command. Today the simulator sends `orderId:eventId`.
- The contract states that `eventId` identifies the event and not the message, that it can have gaps, and that it does
  not order changes of unrelated orders.

### An index without a reader

- The index `idx_order_events_root_order_id` on `order_events (root_order_id, id)` is removed. SPEC-0188 removed the last
  query that used it, yet every event still writes an entry to it.
- The column `root_order_id` stays. The history of an order tree can still be read through `orders`, which has an index
  on the root order, and then by order id and version.

### Data

- Existing data is not converted. The databases, the Kafka topics and the registered schemas are created again.

## Scope

### In scope

- The names above in the contracts, the database, the code, the UI labels and the documentation.
- `eventId` on the three Kafka messages and in the order history, and the numbering of events.
- The two meanings of `orderVersion` on an execution.
- Removing the index `idx_order_events_root_order_id`.
- All consumers in this repository, and new baselines for the contract compatibility tests.

### Out of scope

- Converting or keeping existing orders, events, messages or archived data.
- A version of its own for executions.
- Looking up an event by `eventId` alone, and `eventId` on the stream to the blotter.
- Versions of accounts, limits and instruments (finding 9 of the review).
- `schemaVersion` on order events, which has one clear meaning.
- Other indexes that may be redundant, such as `idx_orders_state`.

## Acceptance Criteria

- **AC-1** — Given an order that is created, accepted, partially filled and filled, when its messages are read, then its
  `OrderMessage`s carry `version` 1, 2, 3, 4, and each equals the `version` of the `order_events` row whose id is the
  message's `eventId`.
- **AC-2** — Given a fill on a market order placed from a client order, when its messages are published, then the
  `OrderMessage`, `Execution` and `OrderExecution` of the market order carry the same `eventId`, and the client order's
  `OrderMessage` carries the `eventId` of the client order's own event.
- **AC-3** — Given two oms-core instances that apply commands to one order tree in turn, when its events are read in
  `eventId` order, then that is their commit order, and each order's `version` rises by 1.
- **AC-4** — Given a fill applied at order version 3, when it is busted at version 4, then the stored execution, the query
  API and the Kafka message all have `orderVersion` 4, and the stored execution and the query API have
  `appliedAtOrderVersion` 3 and `reversedAtOrderVersion` 4.
- **AC-5** — Given a fill applied at order version 3, when it is corrected at version 4, then the original has
  `orderVersion` 4 and `reversedAtOrderVersion` 4, the correcting execution has `orderVersion` and
  `appliedAtOrderVersion` 4, and both `Execution` messages carry the same `eventId` with different `execId`s.
- **AC-6** — Given an order at version n, when a command arrives with an `expectedOrderVersion` other than n, over REST or
  Kafka, then it is refused, no event is appended and the version stays n.
- **AC-7** — Given two concurrent fills on one order at version n, when both are applied, then their events have versions
  n + 1 and n + 2 and different `eventId`s.
- **AC-8** — Given a venue answer from the exchange simulator, when its command is applied, then the event's `causationId`
  is the `eventId` of the `OrderMessage` that the simulator answered.
- **AC-9** — Given the blotter with a snapshot of an order and an execution, when an older live update arrives after a
  newer one, then the row keeps the newer values; a live bust replaces the row of its fill.
- **AC-10** — Given the contracts, the main sources of all modules and the migrated database schema, when a check in the
  build searches them, then none of the replaced names is left with its old meaning.
- **AC-11** — Given a database that still holds orders from before this change, when oms-core starts, then the migration
  stops before it changes anything, with a message that says to recreate the database.
- **AC-12** — Given an order at any earlier version, when it is replayed after fills, a bust and a correction, then the
  order and its executions in force are the same as they were at that version.
- **AC-13** — Given an empty database, when oms-core migrates it, then neither `order_events` nor any of its partitions,
  including one created later by partition maintenance, has an index on `root_order_id`, and the column is still filled
  for every new event.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-contracts, oms-core, oms-streaming-service, oms-exchange-simulator, oms-ui, mission-control, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | **BREAKING** in the command API, the query API, the command header and the three published messages. P-04 forbids renames, so the design must record an exception. The compatibility baselines start again from the new schemas |
| Data (tables, migrations) | New changelog: columns renamed on `orders`, `order_events`, `order_event_keys`, `executions`, `outbox`, `command_log`; one new column on `executions` and one on `outbox`; events numbered one at a time; one index on `order_events` dropped. Primary and replica are recreated |
| Events / Kafka topics | `commands`, `oms_orders`, `oms_executions`, `oms_order_executions`, their dead-letter topics and all their schemas are recreated |
| Consumers (oms-ui, downstream) | All are changed in this ticket and deployed together. No consumer outside this repository is known |
| Knowledge base | Glossary, order, order event, execution and outbox pages, message, command and query API pages, event sourcing, projections, a decision record for the naming rule, the index table in `framework/event-log.md`. Also policies P-04 (exception) and P-08 (names `txNr`) |

## Open Questions

- [resolved] One name everywhere, or `version` on the order? → `version` on the order and its events, `orderVersion`
  elsewhere (maintainer, 2026-12-30).
- [resolved] UUID or database sequence for `eventId`? → A database sequence, numbered one at a time (maintainer,
  2026-12-30).
- [resolved] Keep or convert existing data? → Neither; everything can be recreated (maintainer, 2026-12-30).
- [resolved] Should an execution have its own version? → assumption: no. It never changes without its order, so a second
  counter would repeat the first. To be revisited if executions get changes that leave the order alone, such as
  allocation or settlement.
- [resolved] Include `messageKey`, `apiVersion` and `command`? → assumption: yes. They were proposed with the other names
  and have the same problem.
- [resolved] Remove the unused index on `order_events` here or in a ticket of its own? → Here (maintainer, 2026-12-30).
  This ticket changes the same table and recreates the databases anyway.
