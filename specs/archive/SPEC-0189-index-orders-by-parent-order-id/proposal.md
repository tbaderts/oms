# Proposal — SPEC-0189: Index orders by parent order id

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The market orders of a client order are found through `orders.parent_order_id`, and no changelog creates an index on
that column. Every placement runs two such queries (`countByParentOrderId`, `sumPendingIncreases`), and the cancel and
replace checks run more. They run while the root order's row is locked.

Without an index their cost grows with the whole `orders` table, not with the number of market orders. A small test
database hides this. As the table grows, placements get slower and other commands on the same tree wait longer, up to
the 3 s lock timeout. It is finding 2 of the
[architecture review](../../docs/oms-core-architecture-review-2026-12-30.md). It was found by reading the changelogs;
no query plan was taken.

## What Changes

- `orders` gets an index on `parent_order_id` that covers only orders with a parent.
- Finding the market orders of a client order no longer depends on the size of the table.
- No change in behaviour, API or messages.

## Scope

### In scope

- One new changelog with the index, for the primary and the archive replica.
- A test of the query plans.

### Out of scope

- Removing indexes that may be redundant, such as `idx_orders_state`.
- The open-exposure query under the account lock (TD-26).
- Any load measurement (SPEC-0144).

## Acceptance Criteria

- **AC-1** — Given an empty database, when oms-core migrates it, then `orders` has a valid index on
  `parent_order_id` whose predicate is `parent_order_id IS NOT NULL`.
- **AC-2** — Given a database at the previous changelog that holds client and market orders, when oms-core migrates it,
  then the migration succeeds, the index is valid and every order is unchanged.
- **AC-3** — Given an analysed `orders` table with at least 100,000 orders, when each `OrderRepository` query that
  filters on `parentOrderId` is explained for one client order, then its plan uses the new index and has no sequential
  scan of `orders`.
- **AC-4** — Given the new changelog, when its changeset is inspected by a test, then it creates the index concurrently
  and outside a transaction, so that writes to `orders` are not blocked while it is built.
- **AC-5** — Given the migrated database, when the changeset is rolled back, then the index is gone and the rollback
  reports no error.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-core, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | None |
| Data (tables, migrations) | One new changelog with one index. Each market order's insert maintains one more index; client orders are not in it |
| Events / Kafka topics | None |
| Consumers (oms-ui, downstream) | None |
| Knowledge base | `domain/model/order.md` (indexes of `orders`) |

## Open Questions

- [resolved] Is a concurrent build needed in a development environment? → Yes, as the goal asks. It costs one setting
  and is the right form for a table that commands write all the time.
