---
type: Pattern
title: "Transaction Handling"
description: "One command, one database transaction: how oms-core bounds transactions, locks an order, appends events and stages outbox messages together, what happens on refusal, failure and concurrent change, and the limits on every wait for the database."
tags: [pattern, transactions, concurrency, locking, outbox, timeouts]
status: draft
updated: "2026-12-25T13:30:00Z"
sources:
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/command/CommandDispatcher.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/command/CommandRegistrations.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/lifecycle/OrderLifecycleCommandProcessor.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/execution/ExecutionCommandProcessor.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/repository/OrderRepository.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/commandlog/CommandLogWriter.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/OrderEventAppender.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/TwoInstanceIntegrationTest.java"
  - resource: "repo:oms-core/src/main/resources/application.yml"
  - resource: "repo:oms-core/src/main/java/org/example/oms/config/DatabaseTimeoutGuard.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/config/MigrationConnection.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/projection/ProjectionRebuilder.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/LockTimeoutIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/PoolAndStatementTimeoutIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/CommandLogOneConnectionIntegrationTest.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/command/BeforeTransaction.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/ReferencePriceOutsideTransactionIntegrationTest.java"
---
# Transaction Handling

**Rule: one command is one database transaction.** Everything a command changes (the order, its
executions, the event log entry, the command log entry, the outbox rows and the projection rows)
commits together or not at all. Nothing leaves the process inside that transaction: Kafka is only
written by the outbox relay after commit
([ADR-005](../decisions/ADR-005-transactional-outbox.md), [State Store](../concepts/state-store.md)).

## Where the boundary is

- REST (`CommandController`) and Kafka (`CommandListener`) both call
  `CommandDispatcher.dispatch`, which begins and ends the command's transaction itself, with a
  `TransactionTemplate` (SPEC-0137). It routes through the `CommandRegistry`
  to the processor named by the command type's entry (`OrderCreateCommandProcessor`,
  `ExecutionCommandProcessor`, `OrderPlaceCommandProcessor`, `OrderLifecycleCommandProcessor`,
  `ExecutionLifecycleCommandProcessor`), whose own `@Transactional` joins the same transaction. A
  type with no entry is answered "not yet implemented" (REST 501) and logged `REFUSED` (SPEC-0106).
- The processor runs its task pipeline inside that transaction
  ([Task Orchestrator](../../framework/task-orchestrator.md)). A failing task fails the pipeline,
  and the transaction rolls back. The processor then tells a refusal from a fault with
  `PipelineResults.rollBackAndRethrowFault`: a task that returned a failed result refused the
  command, and the processor returns an unsuccessful result; a task that threw is a fault, and the
  processor throws `PipelineFaultException` (SPEC-0134).
- Scheduled jobs (expiry, end of day) send the same commands through the dispatcher, so they follow
  the same rule.

## Outcomes

| Outcome | Transaction | Command log |
|---|---|---|
| Applied | Commits the change, the event, the outbox and projection rows | `APPLIED` row in the same transaction, flushed before commit so a late failure is still logged as one |
| Refused (business rule, duplicate, version mismatch: a task returned a failed result) | Marked rollback-only: nothing changes | `REFUSED` row, written by `CommandLogWriter` in a transaction of its own **after** the command's has rolled back, so it survives the rollback |
| Failed (an exception, including one a pipeline task threw) | Rolled back | `FAILED` row per attempt, also in a transaction of its own after the rollback; Kafka retries the command or dead-letters it, REST answers with an error (`500` for a task's exception, `409` for a concurrency failure, which includes a [lock timeout](#bounded-waits)) |
| No connection from the pool | Never begins | None: there is no connection to write one with. Kafka retries the command or dead-letters it, REST answers `500` |

**A repeat is a refusal, on both paths.** A command is applied at most once per order because its
`commandId` is stored with its event under a unique key, in the command's own transaction. A Kafka
command always has an id; a REST command must have one, except a create, which
`(session_id, cl_ord_id)` identifies (SPEC-0145). A fill is also recognised by
`(order_id, exec_id)`. Kafka acknowledges a repeat, REST answers `409 duplicate-command`. A client
that got no answer can therefore send the same command again.

**One connection per command (SPEC-0137).** The dispatcher only decides the outcome inside the
transaction; a `REFUSED` or `FAILED` row is written after the transaction has ended, so the order
lock is released first and the command never waits for a second connection while it holds one.
Connections are held by the EntityManager until it closes (Spring's Hibernate setting). Over Kafka
and in the jobs the EntityManager closes with the transaction, and the row is written on a
connection the pool has back. Over REST the request's open-in-view EntityManager still holds its
connection, and the row's transaction runs on it, because no transaction is active any more. Two
exceptions keep their earlier behaviour: an applied command whose commit fails leaves no row (it may
have committed), and a caller that dispatched inside a transaction of its own would still see the
row written on a second connection; no caller does. The row of an operator's
outbox redrive follows the same rule: it is written after the redrive's transaction (SPEC-0146).

## Concurrency

- **Lifecycle and fill commands lock the order row** (`OrderRepository.findLockedByOrderId`,
  `PESSIMISTIC_WRITE`) before deciding anything, so two commands on one order are serialised across
  threads and instances.
- **The event version is the safety net.** `OrderEventAppender` writes version `txNr + 1`; a second
  writer of the same version breaks the unique `(order_id, version)` constraint and the command is
  retried (Kafka) or answered `409` (REST).
- **Optimistic checks for clients.** A command may carry `expectedVersion`; if the order has moved
  on, the command is refused (SPEC-0050).
- **Several instances** are safe: scheduled jobs and the outbox relay run on one leader per
  database (`service/leadership`), and ids are drawn in blocks that are unique across instances
  (SPEC-0048).

## Bounded waits

**Rule: no command waits for the database without a limit** (SPEC-0136). Every session of
oms-core's connection pool carries three limits, and the pool has one of its own. They are
`oms.database.*` in `application.yml`, in milliseconds, each with an environment variable:

| Wait | Setting | Variable | Default | At the limit |
|---|---|---|---|---|
| For a row or table lock | `lock-timeout-ms` | `DB_LOCK_TIMEOUT_MS` | 3000 | PostgreSQL fails the statement (SQLSTATE `55P03`). The command fails with `CannotAcquireLockException`, a concurrency failure: Kafka retries it with the concurrency back-off and never dead-letters it; REST answers `409` `urn:oms:error:concurrent-modification` with `retryable: true` |
| One statement | `statement-timeout-ms` | `DB_STATEMENT_TIMEOUT_MS` | 30000 | PostgreSQL cancels it (`57014`): `QueryTimeoutException`. Kafka retries for the error policy's window, then dead-letters; REST answers `500` |
| Idle inside a transaction | `idle-in-transaction-timeout-ms` | `DB_IDLE_IN_TRANSACTION_TIMEOUT_MS` | 60000 | PostgreSQL ends the session, which releases its locks. The caller that was stuck fails on its next statement, and the pool replaces the connection |
| For a connection from the pool | `connection-timeout-ms` | `DB_CONNECTION_TIMEOUT_MS` | 5000 | `CannotCreateTransactionException` before the command's transaction begins. Kafka retries for the window, then dead-letters; REST answers `500` |

- **Where the limits come from.** The pool sends the three session limits when it opens a
  connection (`spring.datasource.hikari.data-source-properties.options`). They are the session's
  defaults: `RESET` keeps them, and a job that needs another value for one transaction uses
  `SET LOCAL`, as `PartitionMaintenance` does for its lock limit.
- **0 switches a limit off**, with a WARN line at start-up. It is there for an incident, not for
  normal running. For the connection timeout 0 means a caller waits for a connection without end.
- **`DatabaseTimeoutGuard` refuses to start** an instance whose limits do not fit:
  - the idle limit is not above `kafka.outbox.drain-timeout-ms`. The outbox relay awaits the
    broker inside the transaction that claimed its rows, so PostgreSQL would end its session
    during a slow drain. This is a floor: after the drain the relay dead-letters each failed row
    with a send of up to 10 s before its next statement, and the default leaves 30 s for that. If
    the session is ended all the same, the batch rolls back and is published again;
  - the lock limit is not below the statement limit. A lock wait would then end as a cancelled
    statement, which is not a concurrency failure;
  - `DB_URL`, or `spring.liquibase.url` when one is set, carries an `options` parameter. The
    driver would use it in place of the pool's, and the limits would silently not apply.
- **A command takes its row locks through JPA** (`@Lock` on a repository query, as
  `OrderRepository.findLockedByOrderId` and `AccountLimitRepository.findLockedByAccount` do).
  Hibernate turns the lock timeout into the concurrency failure. Spring's JDBC translation does
  not: through `JdbcTemplate` it is an `UncategorizedSQLException`, which the Kafka path would
  retry only for the window and REST would answer `500`.
- **A lock wait can also show only when the changes are written.** An insert that waits behind a
  table lock fails at the flush, not at a repository call: a fill's projection row while the
  projection is rebuilt. `CommandDispatcher` flushes an applied command itself and throws a
  concurrency failure of that flush as Spring's `ConcurrencyFailureException`, so it is retried
  or answered `409` like any other. Code that flushes an `EntityManager` directly anywhere else
  gets the raw JPA exception and has to do the same.
- **Liquibase migrates on a connection of its own** (`MigrationConnection`), with the same
  credentials. It keeps the lock limit and has no statement or idle limit, so a long migration
  statement is not cancelled, and DDL that cannot get its table lock fails instead of queueing
  every reader behind it. `spring.liquibase.url`, `user` and `password` are used when set, for a
  deployment that migrates with a role of its own.
- **The query service** (profile `query`) has the same limits and stays read-only.
- **A job that needs longer sets its own limit for its transaction.** The projection rebuild
  reads whole tables, so it runs `SET LOCAL statement_timeout = 0` once it has its table lock; it
  must get that lock within the lock limit, or it fails and is run again
  ([Projections](../concepts/projections.md#rebuild),
  [TD-19](../technical-debt/technical-debt-register.md)).
- **Not bounded:**
  - a transaction as a whole: many short statements can still add up;
  - sessions outside the pool: the leader's connection (`service/leadership`), the pool to the
    archive replica (`archive/ReplicaDatabase`), and anyone's `psql`. A `psql` session that
    holds a row lock makes the commands on that order fail and retry until it ends.
- **What follows for callers.** Creates of one account queue on the account's limit row. A create
  that waits there for more than the lock limit now fails as retryable where it used to wait.

## Do and don't

- Do put `@Transactional` on the entry point of a write path, and keep the work inside it short:
  no remote calls, no waiting.
- Do read with `@Transactional(readOnly = true)` on the query side
  ([Query Engine](../../framework/query-engine.md)).
- Don't publish to Kafka, call another service, or write a file inside a command transaction.
  A command that needs another service's answer gets it before its transaction begins: the
  dispatcher runs `BeforeTransaction` first and closes its scope after the transaction and the
  command-log row. That is how a MARKET create's reference price is fetched (SPEC-0138), so a slow
  price service holds no connection.
- Don't catch and swallow an exception inside a pipeline: let the transaction roll back and the
  command log record it. A task catches an exception only to turn a known failure into a refusal
  (the unique `(session_id, cl_ord_id)` into "duplicate order").

- Do take a row lock in a command with `@Lock` on a repository query, not with `JdbcTemplate`
  ([Bounded waits](#bounded-waits)).

Tests: `TwoInstanceIntegrationTest`, `OrderVersionTwoInstanceIntegrationTest` and
`DuplicateCommandIntegrationTest` prove the concurrency rules against PostgreSQL;
`LockTimeoutIntegrationTest`, `PoolAndStatementTimeoutIntegrationTest` and
`DatabaseTimeoutDefaultsIntegrationTest` prove the bounded waits.
