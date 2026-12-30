---
type: Pattern
title: "Transactions and Locking"
description: "One command, one database transaction in oms-core: where the transaction begins and ends for each command, the lock order in an order tree, isolation, the version check, the limits on every database wait, what is retried, and what runs after commit."
tags: [pattern, transactions, locking, concurrency, isolation, deadlock, timeouts, retry]
status: stable
updated: "2026-12-30T17:35:40Z"
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/command/CommandDispatcher.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/command/BeforeTransaction.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/commandlog/CommandLogWriter.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/tree/TreeLock.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/repository/OrderRepository.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OrderEventAppender.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/config/CommandBackOffs.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/config/DatabaseTimeoutGuard.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/config/MigrationConnection.java"
  - resource: "repo:oms-core/src/main/resources/application.yml"
  - resource: "repo:oms-core/src/main/resources/db/changelog/037-orders-parent-order-id-index.yaml"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderTreeConcurrencyIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/LockTimeoutIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/PoolAndStatementTimeoutIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/TwoInstanceIntegrationTest.java"
relations:
  decidedBy: [ADR-005]
---
# Transactions and Locking

**One command is one database transaction.** The order, its executions, the events, the command log
entry, the outbox rows and the projection rows commit together or not at all. Kafka is written only by
the outbox relay after the commit
([ADR-005](../decisions/ADR-005-transactional-outbox.md)).

## The command path

REST, Kafka and the scheduled jobs all call `CommandDispatcher.dispatch`, which begins and ends the
transaction itself with a `TransactionTemplate`.

1. **Length limits** (`CommandStringLimits`). A command with a string that is too long is refused before
   any transaction.
2. **Work before the transaction** (`BeforeTransaction`). A call to another service happens here, for
   example the reference price of a MARKET create. A slow price service holds no lock.
3. **The transaction begins.** The dispatcher checks whether the order tree is
   [held behind a dead letter](kafka-messaging.md#held-behind-a-dead-letter), then runs the pipeline
   of the command's processor. The `@Transactional` on the processor joins this transaction.
4. **It ends.** An applied command gets its `APPLIED` row in the command log, is flushed and commits.
   Any other outcome rolls back.
5. **After the rollback** a `REFUSED` or `FAILED` row is written in a transaction of its own.

A refusal is a task that *returns* a failed result. A task that *throws* is a fault: the processor throws
`PipelineFaultException` and the cause decides about a retry
([Task Orchestrator](../../framework/task-orchestrator.md#error-handling)).

## Locks and pipeline of each command

Each pipeline runs in one transaction. This table shows what it locks and which tasks it runs, in
order.

| Command | Row locks | Tasks |
|---|---|---|
| Create | the account's limit row, if an exposure limit applies | `CheckExpectedVersionTask`, `ValidateOrderTask`, `AssignOrderIdTask`, `AssignExpireTimeTask`, `SetOrderStateTask`, `PersistOrderTask`, `PublishOrderEventTask` |
| Lifecycle | tree | `LoadOrderTask` (locks), `DeduplicateCommandTask`, `CheckExpectedVersionTask`, `ValidateLifecycleActionTask`, `ApplyLifecycleActionTask`, `SaveOrderTask`, `PublishOrderEventTask`, `FanOutToChildrenTask`, `RippleToParentTask` |
| Placement | tree | `PlaceOrderTask` (locks), `DeduplicateCommandTask`, `CheckExpectedVersionTask`, `ValidatePlacementTask`, `BuildMarketOrderTask`, `SetOrderStateTask`, `PersistOrderTask`, `PublishOrderEventTask`, `RecordPlacementTask` |
| Fill | tree, by the processor | `DeduplicateCommandTask`, `DeduplicateExecutionTask`, `CheckExpectedVersionTask`, `ValidateExecutionTask`, `CalculateOrderQuantitiesTask`, `DetermineOrderStateTask`, `PersistExecutionTask`, `UpdateOrderTask`, `PublishExecutionEventTask`, `ProjectTask`, `RippleToParentTask` |
| Bust, whack, correct | tree, by the processor | `DeduplicateCommandTask`, `CheckExpectedVersionTask`, `ValidateExecutionLifecycleTask`, `ApplyExecutionLifecycleTask`, `RecordExecutionLifecycleTask`, `ProjectTask`, `RippleToParentTask` |

## Outcomes

This table shows what each outcome does to the transaction and the command log.

| Outcome | Transaction | Command log |
|---|---|---|
| Applied | commits | `APPLIED`, in the same transaction |
| Refused: a business rule, a duplicate, a version mismatch, a held tree | rolled back | `REFUSED`, written after the rollback |
| Failed: an exception | rolled back | `FAILED`, one row per attempt, written after the rollback |
| No connection from the pool | never begins | no row |
| The commit itself fails | unknown to the caller | no row, because it may have committed |

**A command needs one connection.** The `REFUSED` or `FAILED` row is written after the transaction has
ended, so the locks are free and no command waits for a second connection while it holds the first
(`CommandLogOneConnectionIntegrationTest`).

A repeated command is refused too: [Idempotence](../concepts/idempotence.md).

## Order in which rows are locked

**A command on an existing order locks the root of its tree first, then the order itself** (`TreeLock`).
A standalone order is its own root and is locked once.

- Commands on one tree run one after the other, across threads and instances. Different trees run in
  parallel.
- Every transaction locks in the same direction, so two commands of a tree cannot deadlock.
- The root's id is read without a lock, because it never changes.
- Child orders are not locked by the fan-out; it changes them under the root's lock.
  `RippleToParentTask` locks the parent only when it is not the root.

| Other lock | Taken by | Purpose |
|---|---|---|
| Limit row of the account | a create with an exposure limit (`AccountLimitRepository.findLockedByAccount`) | reads the open exposure and adds to it without a race; creates of one account queue here |
| Outbox rows | the relay, when it claims a batch | at a change of leader, the new one waits until the old one has finished its batch |
| Order row | `RetentionJob` | checks again that the order is closed and unchanged before it is deleted |
| Whole projection table | `ProjectionRebuilder`, `LOCK TABLE … IN EXCLUSIVE MODE` | fills wait at their projection row while it is rebuilt |

A lock taken through a repository (`PESSIMISTIC_WRITE`) is `SELECT … FOR NO KEY UPDATE` on PostgreSQL;
`RetentionJob` uses `FOR UPDATE`. Both wait for the holder and last until the transaction ends. What
the tree commands do: [Order Tree](../../domain/concepts/order-tree.md).

## Isolation level

Commands run at the database's default, which is READ COMMITTED in PostgreSQL; oms-core does not set it.
They are correct because of the row locks and unique keys, not because of the isolation level.

A read that needs several queries to agree uses a read-only REPEATABLE READ transaction:
`OrderQueryService`, `ExecutionQueryService` and the sample check of `EventLogReconciler`. A reader takes no
row lock and does not block a command.

## Optimistic check

Two version checks stand behind the locks.

- **The event version is the safety net.** `OrderEventAppender` writes version `txNr + 1`. If another
  transaction already wrote it, the unique key on `(order_id, version)` fails and the command counts as
  a concurrency failure. There is no JPA `@Version` field.
- **`expectedVersion` is the client's check.** A command may carry the version of the order its sender saw
  (0 for a create). `CheckExpectedVersionTask` refuses the command if the order has moved on. It is not
  retried, because the sender has to look again.

## Leader election with advisory locks

Work that must run on one instance only is guarded by two PostgreSQL advisory locks
(`service/leadership`), not by row locks.

| Role | Work |
|---|---|
| `OUTBOX_RELAY` | draining the outbox |
| `SCHEDULER` | expiry, end of day, retention, partition maintenance, reconciliation, instrument sync |

The leader holds the lock on a connection of its own, outside the pool. If the session ends, the role is
lost and another instance takes it. The metric is `oms.leadership.held{role}`.

## Bounded waits

**No command waits for the database without a limit.** The limits are `oms.database.*` in
`application.yml`, in milliseconds.

| Wait for | Setting | Variable | Default | At the limit |
|---|---|---|---|---|
| a row or table lock | `lock-timeout-ms` | `DB_LOCK_TIMEOUT_MS` | 3000 | `CannotAcquireLockException`, a concurrency failure |
| one statement | `statement-timeout-ms` | `DB_STATEMENT_TIMEOUT_MS` | 30000 | `QueryTimeoutException` |
| the next statement in an open transaction | `idle-in-transaction-timeout-ms` | `DB_IDLE_IN_TRANSACTION_TIMEOUT_MS` | 60000 | PostgreSQL ends the session and frees its locks |
| a connection from the pool (8 to 32) | `connection-timeout-ms` | `DB_CONNECTION_TIMEOUT_MS` | 5000 | `CannotCreateTransactionException` before the transaction begins |

- The pool sets the first three when it opens a connection. A job that needs another value for one
  transaction uses `SET LOCAL`: the projection rebuild switches its statement limit off once it has the
  table lock ([Projections](../concepts/projections.md#rebuild)).
- 0 switches a limit off, with a WARN line at start-up. It is meant for an incident.
- The query service (profile `query`) has the same limits.
- **Not bounded:** a transaction as a whole, and sessions outside the pool (the leader's connection, the
  pool to the archive replica, anyone's `psql`).

### Limits that must fit together

`DatabaseTimeoutGuard` stops the start-up if the limits contradict each other:

- the lock limit must be below the statement limit, or a lock wait would end as a cancelled statement,
  which is not a concurrency failure;
- the idle limit must be above `kafka.outbox.drain-timeout-ms` (30000), because the relay waits for the
  broker inside its transaction (checked only with `kafka.enabled=true`);
- `DB_URL` and `spring.liquibase.url` must not carry an `options` parameter, which would replace the pool's limits.

Liquibase migrates on a connection of its own (`MigrationConnection`), with the lock limit but without the
statement and idle limits, so a long migration is not cancelled.

**An index that is built concurrently needs a longer lock limit.** `CREATE INDEX CONCURRENTLY` waits until the
older transactions of the database have ended, not only those on the table. Commands continue meanwhile, so it may wait longer than other DDL.
With the normal limit it would be cancelled, stop the start-up and leave an invalid index behind. Such a changeset
therefore:

- runs outside a transaction (`runInTransaction: false`), with each statement as its own `sql` change;
- raises `lock_timeout` to 2 minutes first and resets it at the end. It leaves a longer limit alone, and no limit too,
  because the archive replica migrates without one;
- drops the index if it exists before it creates it, so that the next start repairs a failed build.

Changelog 037 is the example.

## What is retried

This table shows how each failure is treated on the two paths. The server never retries a REST command.

| Failure | Kafka | REST |
|---|---|---|
| Concurrency: version race, lock timeout, deadlock | retried without end, at most 5 s apart; never dead-lettered | 409 `concurrent-modification`, `retryable: true` |
| Statement timeout, no connection, other retryable fault | retried for 2 minutes, then dead-lettered | 500 |
| Fault that cannot succeed | dead-lettered at once | 500; 400 for an `IllegalArgumentException` thrown outside a task, such as a fill for an unknown order |
| Refusal | acknowledged; a venue's fact is dead-lettered | the refusal's own status |
| Repeat | acknowledged | 409 `duplicate-command`; 400 for a create |
| Held tree | dead-lettered behind the earlier one | 409 `key-held` |

The settings and the classification of exceptions are on
[Kafka Messaging](kafka-messaging.md#consuming-oms-core-commands); the REST answers on
[Exception Handling](../../framework/exception-handling.md).

## Work after commit

Some work starts only when the transaction has committed, as a Spring transaction synchronization:

- `OutboxNudge` wakes the relay. If a nudge is lost, the relay finds the rows at its next poll, 200 ms later;
- order-flow metrics (`OrderFlowMetrics`) and SLA timings are recorded, so a rollback is not counted.

**The relay is the one exception to "no remote call inside a transaction".** It waits for the broker, for up
to 30 seconds, in the transaction that claimed its rows
([Event Publication](../../capabilities/event-publication.md)).

## Rules for new code

- Do keep a command's transaction short: no HTTP call, no Kafka send, no file. Fetch what it needs in
  `BeforeTransaction`.
- Do lock through `TreeLock`, or with `@Lock` on a repository query. With `JdbcTemplate` a lock timeout becomes
  an uncategorised SQL exception, which is not treated as a concurrency failure.
- Do keep the lock order: root before member, and no other order's row after that.
- Do leave exceptions alone in a pipeline. A task catches one only to turn a known failure into a refusal, as
  `PersistOrderTask` does for a duplicate `clOrdId`.
- Don't flush an `EntityManager` directly. An insert that waits behind a table lock fails at the flush with
  a raw JPA exception; `CommandDispatcher` translates it into a `ConcurrencyFailureException` for its own flush.
- Do use `@Transactional(readOnly = true)` for queries.

## Tests

- Locks: `TreeLockTest`, `OrderTreeConcurrencyIntegrationTest`, `TreeRequestConcurrencyIntegrationTest`,
  `PreTradeLimitConcurrencyIntegrationTest`, `ExecutionLifecycleConcurrencyIntegrationTest`.
- Several instances: `TwoInstanceIntegrationTest`, `OrderVersionTwoInstanceIntegrationTest`, `LeadershipTest`.
- Limits: `LockTimeoutIntegrationTest`, `PoolAndStatementTimeoutIntegrationTest`,
  `DatabaseTimeoutDefaultsIntegrationTest`, `DatabaseTimeoutGuardTest`.
- Work before the transaction: `ReferencePriceOutsideTransactionIntegrationTest`.
