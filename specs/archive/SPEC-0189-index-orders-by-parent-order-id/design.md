# Design — SPEC-0189: Index orders by parent order id

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

Seven queries of `OrderRepository` (`oms-core/src/main/java/org/omslab/core/repository/`) filter on `parentOrderId`:
`findByParentOrderId`, `countByParentOrderId`, `existsOpenChild`, `findOpenChildren`, `findPendingChildIds`,
`existsPendingChild` and `sumPendingIncreases`. SPEC-0188 removed the filter from
`existsOpenChildRefusedReplaceSince`. No changelog has an index on `orders.parent_order_id`.

Who runs the changelog:

- **Primary:** Spring Boot, on a connection from `config/MigrationConnection.java`. That connection has no statement
  limit but keeps the lock limit of 3 s (`oms.database.lock-timeout-ms`).
- **Replica:** `archive/ReplicaSchema.java`, with context `replica` and no limits.

No changeset uses `runInTransaction: false` yet. The closest example is changelog 030, which adds an index with plain SQL,
together with its test `OrderEventIndexIntegrationTest`.

Knowledge-base pages read: `domain/model/order.md`, `architecture/patterns/transaction-handling.md`,
`architecture/concepts/state-store.md`.

**Probe.** I tried the index in a throwaway PostgreSQL 16 with 100,000 orders and generic plans. All seven queries used
it. I also held a transaction open on `orders` during the build. With the 3 s lock limit the build was aborted and left
the index behind as invalid.

## Approach

One new changelog, `037-orders-parent-order-id-index.yaml`. No Java production code changes.

A concurrent build waits until the older transactions of the database have ended, not only those on `orders`. Two
things follow:

1. **The build needs a longer lock limit.** The 3 s limit exists because a normal DDL statement makes later readers wait
   behind it. A concurrent build does not, so it may wait longer. The changeset raises it to 2 minutes, which is above the 60 s
   after which PostgreSQL ends an idle transaction, and resets it afterwards.
2. **A failed build must be repeatable.** It leaves an invalid index with the same name, and the next start would fail
   with "already exists". The changeset therefore drops the index first, if it exists.

## Contract Changes

None — no API or message is involved.

## Data & Persistence

`oms-core/src/main/resources/db/changelog/037-orders-parent-order-id-index.yaml`, included at the end of
`db.changelog-master.yaml`:

```yaml
databaseChangeLog:
  - changeSet:
      id: 037-tag-before-orders-parent-order-id-index
      author: oms
      changes:
        - tagDatabase:
            tag: before-037-orders-parent-order-id-index
  - changeSet:
      id: 037-orders-parent-order-id-index
      author: oms
      runInTransaction: false
      changes:
        - sql:
            sql: >-
              SELECT set_config('lock_timeout', '2min', false) FROM pg_settings
              WHERE name = 'lock_timeout' AND setting::int BETWEEN 1 AND 119999
        - sql:
            sql: DROP INDEX CONCURRENTLY IF EXISTS idx_orders_parent_order_id
        - sql:
            sql: >
              CREATE INDEX CONCURRENTLY idx_orders_parent_order_id
              ON orders (parent_order_id) WHERE parent_order_id IS NOT NULL
        - sql:
            sql: RESET lock_timeout
      rollback:
        - sql:
            sql: DROP INDEX idx_orders_parent_order_id
```

- **Each statement is its own `sql` change.** Several statements sent together form one implicit transaction, in which a
  concurrent build is refused.
- **The first statement only raises the limit.** `setting` is in milliseconds, and 0 means no limit. The replica has none and
  keeps it, and so does a primary with a longer limit.
- **`RESET` restores the session's own value:** 3 s on the primary, no limit on the replica. If the build fails, the
  start fails and the session ends.
- **No context,** so the replica gets the index too. There it serves the order search by `parentOrderId`.
- **Client orders are not in the index,** because they have no parent. PostgreSQL uses a partial index for
  `parent_order_id = ?`, since a match cannot be null.
- **Rollback** is a plain `DROP INDEX`. It takes a short exclusive lock on `orders`.
- Existing rows are not changed.

## Events & Messaging

None — no event or message changes.

## Domain, State & Orchestration

None — the queries and their results stay the same.

## Alternatives & Decisions

- **D1: Partial index on `parent_order_id` alone.** Rejected: also indexing `state` or `cancel_state`. A client order has
  few market orders, so filtering them after the lookup is cheap, and the index stays smaller.
  Rejected: a full index, which would also hold every order without a parent.
- **D2: Build it concurrently, with a longer lock limit for this changeset only.** Rejected: keeping 3 s, because one
  longer transaction during the start would fail it (see the probe). Rejected: a higher limit for all migrations, because
  other DDL makes readers wait. Changed during verification (code review F-1): the changeset raises the limit instead of
  setting it, because a fixed value would have given the replica a limit it does not have.
- **D3: Drop before create.** Rejected: `CREATE INDEX … IF NOT EXISTS`, which would accept an invalid index and never
  repair it.
- **D4: Explain the SQL that Hibernate really sends.** The test calls the repository, takes the statements from
  `SqlCounter`, and explains them. Rejected: SQL written by hand in the test, which could differ from the queries.
  `SqlCounter` (test code) gets a method that returns the recorded statements unchanged.
- **D5: No entry in `oms-knowledge-base/log.md`.** It is not a notable change of what is documented.

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| A transaction stays open for more than 2 minutes during the start | The start fails with a lock timeout; the next one drops the invalid index and builds again |
| Two instances start at once | Liquibase's own lock lets one migrate at a time |
| More index writes: the insert of a market order, and each update of it that changes an indexed column such as `state`, adds an entry. The proposal names only the insert | Accepted: one small entry per write, against a table scan under the root lock. Orders without a parent are not affected |
| The planner ignores the index on real data | The plans are read with the default planner settings on 100,000 analysed orders |
| Test databases run PostgreSQL 16, the stack runs 18 | Partial and concurrent indexes work the same in both; nothing here depends on a newer feature |

## Test Strategy

Test classes are below `oms-core/src/test/java/org/omslab/core/`.

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration | `ParentOrderIndexIntegrationTest#migratedDatabaseHasTheIndex` (new) | One valid index on `orders (parent_order_id)` with the predicate `parent_order_id IS NOT NULL` |
| AC-2 | integration | `ParentOrderIndexIntegrationTest#existingOrdersKeepTheirValuesAndRollbackDropsTheIndex` (new) | From the tag before 037 with client and market orders: migration succeeds, index valid, all rows equal before and after |
| AC-3 | integration | `ParentOrderIndexIntegrationTest#everyQueryByParentUsesTheIndex` (new) | With 100,000 analysed orders and default planner settings, each of the seven statements scans the new index and has no sequential scan of `orders`. The list of queries is compared with the methods of `OrderRepository`, so a new one cannot be forgotten |
| AC-4 | unit | `ParentOrderIndexChangelogTest#buildsConcurrentlyOutsideATransaction` (new, package `config`) | The parsed changeset has `runInTransaction` false and creates the index with `CONCURRENTLY` |
| AC-5 | integration | `ParentOrderIndexIntegrationTest#existingOrdersKeepTheirValuesAndRollbackDropsTheIndex` (new) | After the rollback to the tag the index is gone and the rows are unchanged |

One more test covers D3: `ParentOrderIndexIntegrationTest#anInvalidIndexIsBuiltAgain`. It starts from an index of the same
name that is marked invalid, and expects a valid one after the migration.

Added during implementation, for D2: `ParentOrderIndexIntegrationTest#theBuildOutwaitsAnOpenTransactionWithoutBlockingWrites`.
A transaction stays open on `orders` for longer than the session's lock limit. The build waits for it, another
connection writes to `orders` meanwhile, and the migration succeeds. Its method `theLockLimitIsOnlyRaised` covers F-1.

`ParentOrderIndexIntegrationTest` extends `AbstractSqlCountingIntegrationTest` and is in package `integration`. Its filled
table is rolled back after the plans are read, as in `OrderEventIndexIntegrationTest`.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract involved |
| P-02 | Specification before code, generated models only | n/a | No API or message changes |
| P-03 | Never edit generated code | comply | No generated code touched |
| P-04 | Contracts evolve compatibly | n/a | No contract changes |
| P-05 | Every state change is recorded in the event log | n/a | No state change |
| P-06 | Kafka only through the transactional outbox | n/a | No publishing |
| P-07 | Schema changes through new Liquibase changesets | comply | New changelog 037; 001 to 036 are not edited |
| P-08 | Concurrency and idempotency are explicit | comply | Locking is unchanged; the root lock is held for less time |
| P-09 | Commands and queries stay separate | comply | No code path changes |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No transition |
| P-11 | Layering and conventions | comply | Follows changelog 030 and its test |
| P-12 | Jackson 3 only | comply | The test reads plans with `tools.jackson` |
| P-13 | Errors and validation follow the framework specs | n/a | No new errors or validation |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | See Test Strategy; the tests fail before the changelog exists |
| P-15 | Observability | n/a | No new flow; Liquibase logs the changeset |
| P-16 | Security | n/a | No input, secret or access rule involved |
| P-17 | Simplicity and dependencies | comply | One changelog, no dependency |
| P-18 | Modules build standalone | comply | Only oms-core changes |
| P-19 | Documentation follows behaviour | comply | See below |

## Knowledge Base Updates

- `domain/model/order.md`: the market orders of a client order are found through the partial index
  `idx_orders_parent_order_id`. New changelog in `sources`.
- `architecture/patterns/transaction-handling.md`, where it describes `MigrationConnection`: an index that is built
  concurrently raises the lock limit for its own changeset, and why.
