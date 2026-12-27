# Proposal — SPEC-0137: Write refused command log rows after rollback

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

`CommandDispatcher.dispatch` opens the command's transaction (`@Transactional`) and, for a refused
command or one that failed with an exception, writes the `REFUSED` or `FAILED` command-log row
through `CommandLogWriter`'s `REQUIRES_NEW` transaction **while the command's own transaction is
still open**. So that thread holds two pool connections at once, and keeps the order's row lock
(`findLockedByOrderId`, `PESSIMISTIC_WRITE`) until the log row is written and the outer
transaction rolls back
([architecture review R-2](../../../oms-knowledge-base/architecture/assessments/architecture-review-2026-12-16.md)).

- **Who is affected.** Every entry point: REST commands, the Kafka command listener and the
  scheduled expiry and end-of-day jobs. Refusals are common, not exceptional: duplicates,
  redelivered Kafka records, version mismatches, illegal transitions, and every retry of a command
  behind a lock timeout (SPEC-0136) is a `FAILED` row.
- **The failure.** When the pool (32 by default) is nearly used up, every refusing thread holds one
  connection and waits for a second. They wait on each other until the connection timeout (5 s
  since SPEC-0136, 30 s before). The log write then fails, is counted in
  `oms.command_log.write_failures` and swallowed: the audit row is lost, and fills on the same pool
  stall in the meantime. In the extreme, a pool of one connection can never write a refused row.
- **The lock.** The order stays locked for the duration of the second transaction, so the next
  command on the same order waits longer than it has to.
- **Doing nothing** leaves a self-inflicted stall under exactly the load (bursts of duplicates or
  retries) where the pool is under pressure, and audit rows that go missing then.

The ticket goal asks that a refused or failed command use one connection, not two, with the row
written after the command's transaction has ended.

## What Changes

- A refused or failed command holds **one** database connection at a time: its transaction ends
  (rolls back) and returns its connection, and only then is the `REFUSED` or `FAILED` row written.
- The order's row lock is released **before** the `REFUSED` or `FAILED` row is written.
- A refused or failed command's row is written even when the pool has a single connection.
- Unchanged: an applied command's `APPLIED` row is written in the command's own transaction and
  commits with the change; the answers of every entry point (REST status and problem body, Kafka
  acknowledge, retry or dead letter, the scheduled jobs' counts) stay as they are; a command that
  gets no connection still leaves no row and waits only once (SPEC-0136).
- No contract, schema, topic or metric changes.

## Scope

### In scope

- `CommandDispatcher`: run the command in a transaction it starts and ends itself, then write the
  `REFUSED` or `FAILED` row outside it.
- `CommandLogWriter` as far as the new order of calls needs it.
- Tests for one connection per refused or failed command, the released lock, the single-connection
  pool, and that the no-connection case keeps its single wait.
- Knowledge base: the command log, transaction handling and exception handling pages; R-2 closed in
  `log.md`.

### Out of scope

- The pipeline-fault classification (R-1, SPEC-0134) and the refusal audit content (R-9..R-11).
- The price call inside the create transaction (R-3, SPEC-0138).
- A separate connection budget for REST and Kafka.
- The `APPLIED` path and the commit-failure case that leaves no row (unchanged).
- Writing a row for a command that gets no connection (SPEC-0136 decided: none).
- Dispatching inside a caller's transaction: no production caller does it (see Open Questions).

## Acceptance Criteria

- **AC-1** — Given oms-core running with a connection pool of exactly one connection and a `LIVE`
  order, when a command that the rules refuse is sent over REST (an `OrderAcceptCmd` for the `LIVE`
  order), then the answer is the same refusal as with the default pool, it arrives within 2 s, the
  command log has exactly one `REFUSED` row for the command's `commandId`, and
  `oms.command_log.write_failures` is unchanged.
- **AC-2** — Given the same one-connection pool and an outside session that holds the order's row
  lock, when a fill for that order is sent over REST, then it answers `409` retryable within the
  lock timeout + 2 s, the command log has a `FAILED` row for its `commandId` naming the lock, and
  `oms.command_log.write_failures` is unchanged.
- **AC-3** — Given a `LIVE` order, when a refused command for it is dispatched and its `REFUSED`
  row is being written, then at that moment the dispatching thread has no transaction open and
  another session can lock the order's row with `FOR UPDATE NOWAIT`. The same holds for the
  `FAILED` row of a command that failed with an exception.
- **AC-4** — Given a refused Kafka command and a Kafka command that fails with an exception, when
  each is consumed, then the outcomes are as before this change: the refused one is acknowledged
  (or, for a refused fact of the venue, dead-lettered as SPEC-0135 defines) with one `REFUSED` row;
  the failed one is retried with one `FAILED` row per attempt; no order, event, execution or
  outbox row is left by either.
- **AC-5** — Given every connection of the pool in use, when a command arrives over REST, then it
  answers `5xx` within the connection timeout + 1 s, no command-log row is written for it, and
  `oms.command_log.write_failures` is unchanged (no second attempt to get a connection).
- **AC-6** — Given an applied command, when it is dispatched, then its change and its `APPLIED` row
  commit together (one `APPLIED` row, no `REFUSED` or `FAILED` row), and a failure of its final
  flush still leaves one `FAILED` row and no change.
- **AC-7** — Given the existing test suite of oms-core (REST, Kafka listener, scheduled expiry and
  end-of-day, command log), when `./gradlew check` runs, then it passes with no test weakened.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-core, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | None |
| Data (tables, migrations) | None. The same rows are written; only when |
| Events / Kafka topics | None |
| Consumers (oms-ui, downstream) | None: answers unchanged |
| Knowledge base | `domain/model/command-log.md` (How it is written), `architecture/patterns/transaction-handling.md` (Outcomes), `framework/exception-handling.md` if it describes the `REQUIRES_NEW` write, `log.md` (R-2 closed), `oms-core/README.md` if it mentions it |

## Open Questions

- [resolved] What should happen if `dispatch` is called inside a transaction the caller already
  opened? → assumption: no production caller does (REST controller, Kafka listener, expiry and
  end-of-day jobs all call it without one; no test does either). The design picks a behaviour that
  keeps today's outcome for such a caller (join it and write the row on its own) or refuses it
  loudly; either is internal and reversible.
- [resolved] Should a `FAILED` row still be written when the command's transaction could not even
  begin (no connection)? → No: SPEC-0136 decided that case leaves no row and waits once; AC-5
  keeps it.
- [resolved] Is the order between "rollback" and "write the row" visible to callers? → Only in
  timing: the row appears a moment after the rollback instead of a moment before. Readers of the
  command log (operators, the query API) see the same rows.
