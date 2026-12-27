# Proposal — SPEC-0143: Keep a running notional on the order

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

Every fill sums all earlier fills of its order, and of its order tree, to compute the average
price. This is finding R-20 of the
[architecture review](../../../oms-knowledge-base/architecture/assessments/architecture-review-2026-12-16.md).

- `CalculateOrderQuantitiesTask` calls `ExecutionRepository.sumNotionalByOrderId` on every fill.
- `RippleToParentTask` calls `sumNotionalByRootOrderId` on every fill of a child order.
- `ApplyExecutionLifecycleTask` calls `sumNotionalByOrderId` on every bust and correction.

The cost of a fill therefore grows with the number of fills before it. A client order worked in a
thousand slices reads a thousand executions twice for its last fill, inside the transaction that
holds the tree lock. At the target of 1,000 executions per second this is the second per-fill cost
that grows with the size of an order (the first is SPEC-0142).

If nothing is done, large orders get slower with every fill and hold their lock longer.

## What Changes

- **The order keeps a running notional**: the sum of `lastQty × lastPx` over its fills, exact in
  decimal arithmetic.
- **`avgPx` is derived from it**: running notional divided by `cumQty`, with the scale and rounding
  used today.
- **A fill adds** `lastQty × lastPx` to the order's running notional, and to that of each ancestor
  in its tree.
- **A bust subtracts** the busted fill's notional. **A correction** subtracts the old notional and
  adds the new one. Both ripple to the ancestors the same way.
- **No fill, bust or correction sums executions any more.**
- **Existing orders are backfilled** from their executions by the migration.
- **An order rebuilt from its event log has the same running notional** as the stored order.
- **The reconciler compares** the running notional of each sampled order with the sum over its
  executions and reports a difference as an inconsistency.
- `avgPx` values do not change: for every sequence of fills, busts and corrections the result is
  the one the sum gives today.

## Scope

### In scope

- The running notional on the order, for an order and for its ancestors.
- Deriving `avgPx` from it on fills, busts and corrections.
- The backfill of existing orders.
- The reconciler's comparison.
- The knowledge-base pages on the order, the quantities and execution processing.

### Out of scope

- **Publishing the notional.** It is not added to the command API, the query API or the Avro
  messages. `avgPx` stays the published figure.
- **The open-exposure sum under the account lock** (`sumOpenExposure`), measured in the create
  path profile. It is a different sum with its own ticket.
- **Changing the scale or rounding of `avgPx`.**
- **Each fill's own `avgPx` as of that fill** on the execution: it keeps its meaning.

## Acceptance Criteria

- **AC-1** — Given an order with 200 fills, when the next fill is applied, then no statement that
  sums executions runs, and the number of SQL statements is the same as for the second fill of an
  order.
- **AC-2** — Given fills of 100 at 10.00, 50 at 10.10 and 25 at 9.95 on one order, when each is
  applied, then the order's running notional is 1,000.00, 1,505.00 and 1,753.75, and `avgPx` after
  each equals the running notional divided by `cumQty` at today's scale and rounding.
- **AC-3** — Given an order with three fills, when the second is busted, then the running notional
  falls by that fill's `lastQty × lastPx`, and `avgPx` is that of the two remaining fills. When
  every fill is busted, the running notional is 0 and `avgPx` is what today's code gives for an
  order without fills.
- **AC-4** — Given an order with a fill of 100 at 10.00, when the fill is corrected to 80 at 10.05,
  then the running notional changes from 1,000.00 to 804.00 and `avgPx` follows.
- **AC-5** — Given a client order with two market orders below it, when fills arrive on both
  children, then the client order's running notional is the sum of all the children's fills, and
  its `avgPx` equals the value the tree sum gives today.
- **AC-6** — Given a fill redelivered with the same `execId`, when it is acknowledged as a repeat,
  then the running notional of the order and of its ancestors is unchanged.
- **AC-7** — Given a database with filled orders from before the migration, when the migration has
  run, then each order's running notional equals the sum of `lastQty × lastPx` over its
  executions that count today, and an order without fills has 0.
- **AC-8** — Given an order with fills, a bust and a correction, when it is rebuilt from its event
  log, then the rebuilt order's running notional equals the stored one.
- **AC-9** — Given an order whose stored running notional differs from the sum over its
  executions, when the reconciler samples it, then `oms_event_log_inconsistent` is above 0 and a
  log line names the order and both values.
- **AC-10** — Given the existing tests of average price on fills, busts, corrections and order
  trees, when they run against the new code, then every expected `avgPx` is unchanged.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-core, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | None. The notional is not published |
| Data (tables, migrations) | One new Liquibase changelog (next free number): a notional column on `orders`, backfilled from the executions. The order snapshot in `order_events` gains the field; older snapshots are read without it (design: upcast or recompute) |
| Events / Kafka topics | None |
| Consumers (oms-ui, downstream) | None |
| Knowledge base | `domain/model/` pages on the order and the quantities, `capabilities/execution-processing.md`, the reconciliation section of the event-log page, `log.md` (R-20 closed) |

## Open Questions

- [resolved] Is the running notional part of the order snapshot? → assumption: yes, so that replay
  rebuilds it without reading executions. The design decides how snapshots written before this
  change are read (AC-8 holds for them too).
- [resolved] Which executions count in the backfill? → the ones `sumNotionalByOrderId` counts
  today, so busted fills are left out the same way.
- [resolved] One column or two for a parent (own fills and the tree's)? → assumption: one. A
  client order has no fills of its own; its notional is its tree's. The design confirms that no
  order has both.
- [deferred] Should `sumNotionalByOrderId` and `sumNotionalByRootOrderId` be removed? → They stay
  for the reconciler and the backfill. Removing them from the fill path is what the goal needs.
