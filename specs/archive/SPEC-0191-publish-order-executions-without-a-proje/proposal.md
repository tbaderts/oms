# Proposal — SPEC-0191: Publish order executions without a projection table

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

For each fill, bust and correction, oms-core publishes an `OrderExecution` message on `oms_order_executions`. It holds
the fill together with the order as of that fill, so that a downstream system such as booking does not have to query the
order. That message is the purpose of the projection.

oms-core also saves the same data in the table `order_execution_projection`. The message does not need it: it is built in
memory from the order and the execution, and then copied into the table. Only `GET /api/query/executions` reads the
table, and no caller of that endpoint was found in this repository, the developer cockpit or the knowledge server. The
blotter and the streaming service use `/api/query/executions/search`, which reads the `executions` table.

The table still has a cost:

- Each fill does an extra lookup and an extra write with five indexes, while it holds the lock on the order tree.
- The rows are replicated to the query database, checked before archiving, and deleted by archiving.
- It needs a rebuild tool, which blocks fills and loads the whole event log into memory while it runs (TD-19).

This is finding 16 of the
[architecture review](../../docs/oms-core-architecture-review-2026-12-30.md).

## What Changes

- The `OrderExecution` message stays as it is: same topic, key, content and moments of publication. It is still written
  to the outbox in the same transaction as the fill.
- The table `order_execution_projection` is removed from the primary and the query database, and is no longer
  replicated.
- **BREAKING:** `GET /api/query/executions` is removed, with its models in the query API contract. No caller is known.
  `GET /api/query/executions/search` and all order queries stay.
- **BREAKING:** the operator endpoint `POST /actuator/projections/{name}/rebuild` and the metric
  `oms.projection.rebuild` are removed. There is nothing left to rebuild.
- Archiving no longer handles the table.

## Scope

### In scope

- The changes above in oms-core, the query API contract, the database and the documentation.
- The code that exists only for stored projections, including the rebuild.
- Closing TD-19.

### Out of scope

- Any change to the content of `OrderExecution`. Its field names change in SPEC-0190.
- Changes to the queries for orders, executions and the order history.
- Publishing past messages again from the event log (TD-23). The table does not help with that today either.
- The booking service itself (FR-043).

## Acceptance Criteria

- **AC-1** — Given a market order, when it receives a fill and that fill is then busted, whacked or corrected, then each
  step publishes one `OrderExecution` on `oms_order_executions` with the same key and field values as before this change.
- **AC-2** — Given a fill whose transaction is rolled back after its message was staged, when the outbox is read, then it
  holds no `OrderExecution` for that fill, and the order, its events and its executions are unchanged.
- **AC-3** — Given a fill that was already applied, when the same `execId` is delivered again, then no second
  `OrderExecution` is staged.
- **AC-4** — Given a primary and a query database that hold orders and projection rows, when the new version migrates
  them, then `order_execution_projection` and its sequence are gone from both, the publication `oms_history` does not
  list the table, and the orders, events and executions are unchanged.
- **AC-5** — Given the migrated databases, when a new order is created and filled, then the order and its execution
  arrive in the query database, and the query service returns them from the order search and from
  `/api/query/executions/search`.
- **AC-6** — Given a closed order that is due for archiving, when the retention job runs, then the order is verified on
  the replica and removed from the primary.
- **AC-7** — Given the running service, when `GET /api/query/executions` or
  `POST /actuator/projections/order_execution/rebuild` is called with sufficient rights, then the answer is 404.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-contracts, oms-core, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | **BREAKING** in the query API: one operation and its models are removed. P-04 asks for a version and a list of the consumers; the design must cover it. Avro: none |
| Data (tables, migrations) | New changelog: take the table out of the publication, then drop the table and its sequence. The design must fix the order between primary and query database, so that replication does not stop |
| Events / Kafka topics | None. `oms_order_executions` and its schema are unchanged |
| Consumers (oms-ui, downstream) | None known. oms-ui and the streaming service do not use the removed endpoint |
| Knowledge base | Order-execution projection page (becomes a page about the message, or merges into the message API), projections, event sourcing, retention and archive, state store, query API, message API, observability, FR-054, FR-069, ADR-008, TD-19 |

## Open Questions

- [resolved] Does anyone need to query the projection? → No. Orders and executions must stay queryable, the projection
  must not (maintainer, 2026-12-30).
- [resolved] Does the message carry what booking needs? → Yes, for what FR-043 lists: the fill, the order as of the fill,
  `tradeDate`, the action (`execType`), the corrected fill (`execRefId`), and `orderId`, `execId` and `orderVersion` to
  detect duplicates.
- [resolved] Keep the removed endpoint and serve it from `executions` and the event log? → assumption: no. No caller is
  known, and it can be added later if one appears.
- [deferred] Should the message also carry `securityIdSource`? It has `securityId` without saying which kind of id it
  is. → Safe to defer: it is a new optional field, and can be added when booking is specified.
- [resolved] Before or after SPEC-0190? → assumption: before, so that the rename has less to change.
