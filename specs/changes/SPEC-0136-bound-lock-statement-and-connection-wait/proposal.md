# Proposal — SPEC-0136: Bound lock, statement and connection waits

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

A command in oms-core can wait on the database for as long as the thing it waits for lives
(finding R-4 of the
[architecture review](../../../oms-knowledge-base/architecture/assessments/architecture-review-2026-12-16.md)).

- **Row locks.** Every command that changes an order takes the row lock of its tree's root, then
  its own (`TreeLock`, `SELECT … FOR UPDATE`). A create for an account with limits takes the
  account's limit row (`AccountLimitRepository.findLockedByAccount`). Neither has a timeout. The
  holder is normally another command, done in milliseconds. It can also be a transaction that is
  stuck, a table lock taken by a projection rebuild, or a `psql` session someone left open.
- **Statements.** No `statement_timeout` is set. A statement that the database does not finish
  holds its connection and its thread.
- **Sessions idle in a transaction.** No `idle_in_transaction_session_timeout` is set. A
  transaction of oms-core whose thread hangs between two statements keeps its locks until the
  process ends.
- **The pool.** Hikari's `connection-timeout` is its default of 30 s. When the 32 connections are
  taken by waiting commands, every other command waits half a minute before it fails.

What this does. Over Kafka, a consumer thread that waits longer than `max.poll.interval.ms` (five
minutes by default) is removed from the group and its partitions are delivered again. Over REST the
caller's request hangs. In both cases nothing says why, until someone looks at `pg_locks`.

The code is already prepared for the bounded case: `CommandBackOffs` treats a lock timeout as a
concurrency failure, which is retried without using up the dead-letter budget, and the REST advice
answers a concurrency failure with 409 and `retryable: true`. No timeout is configured, so that
path never runs and no test shows it works.

## What Changes

- **Sessions of oms-core's connection pool carry three limits**, each configurable:

  | Setting | Default | What ends |
  |---|---|---|
  | `lock_timeout` | 3 s | a wait for a row or table lock |
  | `statement_timeout` | 30 s | one statement |
  | `idle_in_transaction_session_timeout` | 60 s | a session that sits in an open transaction without running anything |

- **The pool's `connection-timeout` is 5 s** (was 30 s), configurable.
- **A lock timeout is a concurrency failure, end to end.**
  - Over Kafka the command is retried with the concurrency back-off, for as long as the lock is
    held, and is not dead-lettered; when the lock is released it is applied once.
  - Over REST it is answered 409 `urn:oms:error:concurrent-modification` with `retryable: true`,
    after about the lock timeout.
  - This holds for the tree lock and for the account limit row.
- **A statement the database cancels** (`statement_timeout`) fails its command as a transient
  failure: over Kafka it is retried under the error policy's window, over REST it is answered 500,
  as an unexpected database failure is today.
- **A session idle in a transaction past the limit is ended by PostgreSQL**, which releases its
  locks. The command waiting behind it proceeds.
- **A command that cannot get a connection fails after 5 s**, not 30 s. Over Kafka it is retried
  under the error policy; over REST it is answered 500, as today.
- **oms-core refuses to start** when `idle_in_transaction_session_timeout` is not greater than the
  outbox relay's drain timeout (`kafka.outbox.drain-timeout-ms`, 30 s). The relay awaits the
  broker's acknowledgements inside its claiming transaction; a lower limit would end that session
  in the middle of a drain.
- **Schema migrations are not bound by `statement_timeout`.** A changeset that builds an index on
  a large table may run longer than any command statement should.
- **The read-only query service** (profile `query`) gets the statement and connection limits too.
  Its sessions stay read-only. A query that runs longer than the statement timeout is cancelled
  and answered 500, there and on the query API of the command instance.

Nothing changes in a contract, a table or a message.

## Scope

### In scope

- The three session limits and the connection timeout on oms-core's main connection pool, with
  defaults and environment variables.
- Tests that show a lock timeout on the tree lock and on the account limit row is retried over
  Kafka and answered 409 over REST.
- The start-up check against the relay's drain timeout.
- Migrations without the statement timeout.
- Knowledge base: the transaction pattern, the configuration reference, the runbook for what an
  operator sees.

### Out of scope

- **A limit on a whole transaction** (`transaction_timeout`, or a Spring transaction timeout). The
  three limits bound each wait and each statement, not their sum. The tests run on PostgreSQL 16,
  which has no `transaction_timeout`.
- **Another REST status for a pool timeout or a cancelled statement.** They stay 500
  (`urn:oms:error:internal`). A 503 with `retryable` would be more exact, but the command API
  documents no 503 for commands, so it is a contract change.
- **Sessions that are not the pool's**: an operator's `psql`, the leadership connection
  (`Leadership`), and the pool to the archive replica (`ReplicaDatabase`). A command waiting behind
  such a session is bounded by its own `lock_timeout`. No default is set on the database or the
  role, which would also bind operators and migrations.
- **The Kafka consumer's `max.poll.interval.ms`.** With the limits, one attempt cannot come near it.
- **Moving the price-service call out of the transaction**: SPEC-0138.
- **An alert on lock timeouts or pool timeouts**: SPEC-0140. The pool's own metrics
  (`hikaricp_connections_timeout_total`, `hikaricp_connections_pending`) exist already.
- **The projection rebuild's table lock** (technical debt F-15). While it holds the table, fills
  now fail with a lock timeout and are retried, where they waited.

## Acceptance Criteria

- **AC-1** — Given oms-core started with its default configuration, when a connection of its pool
  is asked for `lock_timeout`, `statement_timeout` and `idle_in_transaction_session_timeout`, then
  it answers 3 s, 30 s and 1 min, and the pool's connection timeout is 5 s; given each of the four
  is set by its environment variable, then the sessions and the pool carry the configured value.
- **AC-2** — Given another database session holds the row lock of an order for longer than the
  retry window (`kafka.error-policy.retry-for`), when an `ExecutionCreateCmd` for that order
  arrives on the command topic, then while the lock is held the command log gets `FAILED` rows for
  it and no `REFUSED` row, no execution is stored and no record is written to the command
  dead-letter topic; and when the lock is released the fill is applied exactly once: one
  execution, one `APPLIED` row.
- **AC-3** — Given another database session holds the row lock of an order, when a fill and an
  `OrderCancelRequestCmd` for it are sent over the command API, then each is answered 409 with
  type `urn:oms:error:concurrent-modification` and `retryable: true`, in less than the lock
  timeout plus two seconds, and nothing is stored; and when the lock is released the same
  requests succeed.
- **AC-4** — Given another database session holds the limit row of an account, when an order
  create for that account is sent over the command API, then it is answered 409 `retryable` in
  less than the lock timeout plus two seconds and no order is stored; and when the same create
  arrives on the command topic, then it is retried, not dead-lettered, and after the row is
  released exactly one order is stored.
- **AC-5** — Given a statement on a pooled connection that runs longer than `statement_timeout`,
  when the limit passes, then PostgreSQL cancels it (SQLSTATE 57014), the caller gets a
  `QueryTimeoutException`, the connection is usable afterwards, and the error policy classifies
  that exception as retryable.
- **AC-6** — Given a pooled session that holds the row lock of an order and then runs nothing,
  when `idle_in_transaction_session_timeout` passes, then PostgreSQL ends that session, and a fill
  for the order that arrived on the command topic meanwhile is applied exactly once.
- **AC-7** — Given every connection of the pool is in use, when a command is sent over the command
  API, then it is answered with a 5xx in less than the connection timeout plus two seconds; and
  when a command arrives on the command topic, then it is retried and, after connections are
  returned, applied exactly once.
- **AC-8** — Given a configuration whose `idle_in_transaction_session_timeout` is not greater than
  `kafka.outbox.drain-timeout-ms`, when oms-core starts, then start-up fails with a message that
  names both settings and their values; given the defaults, then it starts.
- **AC-9** — Given a statement timeout of one second, when the schema migration's connection runs
  a statement that takes longer, then the statement completes.
- **AC-10** — Given oms-core in profile `query`, when a connection of its pool is asked, then it
  answers the configured `statement_timeout`, its pool has the configured connection timeout, and
  a write on it still fails with SQLSTATE 25006.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-core, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | None |
| Data (tables, migrations) | None. Session settings only; no changeset |
| Events / Kafka topics | None. A command that met a lock timeout is retried on the existing path |
| Consumers (oms-ui, downstream) | A REST caller can now get 409 `retryable`, or a 500 after five seconds, where the request used to hang. No consumer needs a change; `docker-compose.yml` runs on the defaults |
| Knowledge base | `architecture/patterns/transaction-handling.md`, `framework/exception-handling.md`, `infrastructure/local-docker-stack.md` (environment variables), `infrastructure/observability.md` (what an operator sees), `log.md` |

## Open Questions

- [resolved] Which values? → assumption: `lock_timeout` 3 s (the goal says "a few seconds"; a
  command holds its locks for milliseconds, so three seconds means something is stuck),
  `statement_timeout` 30 s (no command statement comes near it; the query API's searches on the
  command instance share the pool), `idle_in_transaction_session_timeout` 60 s (must exceed the
  relay's 30 s drain timeout, and the price-service call of about 4 s that a create makes inside
  its transaction), connection timeout 5 s (the goal says "well under 30 s"). All four are
  environment variables; changing one needs a restart, not a release.
- [resolved] Does the relay need a different idle limit than commands? → assumption: no. One
  limit above the drain timeout, checked at start-up (AC-8). A session of its own for the relay
  would be a second pool to size and watch.
- [resolved] Do migrations keep `lock_timeout`? → assumption: yes. A DDL statement that waits for
  a table lock makes every later reader of that table wait behind it; failing start-up after
  three seconds is better than blocking the table. Only `statement_timeout` is lifted for them.
- [resolved] Do the scheduled jobs (retention, partition maintenance, reconciliation, projection
  rebuild) need longer limits? → assumption: no. Their statements are per order or per page, and
  partition maintenance already sets its own lock timeout. The design checks each one; a job that
  needs longer gets its own limit, and the full test run covers them.
- [resolved] Is the query service in scope, since it runs no commands? → assumption: yes, for the
  statement and connection limits. It reads the same configuration; leaving it out would need an
  explicit override, and an unbounded query holds a connection just the same.
- [deferred] Should a pool timeout or a cancelled statement answer 503 over REST? → It needs a 503
  in the command API contract. Safe to defer: the wait is bounded either way, and Kafka retries.
- [deferred] A limit on the whole transaction → safe to defer: each wait in it is bounded by this
  ticket; PostgreSQL 17's `transaction_timeout` can be added when the test image moves on.
