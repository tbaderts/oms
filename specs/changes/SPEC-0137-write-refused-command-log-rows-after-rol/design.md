# Design — SPEC-0137: Write refused command log rows after rollback

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- `oms-core/src/main/java/org/example/oms/service/command/CommandDispatcher.java`: `dispatch` is
  `@Transactional` (REQUIRED). Inside it `dispatchBound` routes the command, and:
  - applied: `commandLog.applied(…)` (writer method is `MANDATORY`, joins) and `flush()`;
  - an exception from `route` or `flush`: `commandLog.failed(…)`, then rethrow. The `@Transactional`
    proxy rolls back after that;
  - refused or unsupported: `markRollbackOnly()` (`TransactionAspectSupport.currentTransactionStatus()`),
    then `commandLog.refused(…)`.
- `oms-core/src/main/java/org/example/oms/service/commandlog/CommandLogWriter.java`: `refused` and
  `failed` write through a `TransactionTemplate` with `PROPAGATION_REQUIRES_NEW`, never throw, count
  failures in `oms.command_log.write_failures`.
- So `failed` and `refused` run **while the command's transaction is open**. `REQUIRES_NEW`
  suspends it, and the suspended transaction keeps its connection and the order's row lock
  (`OrderRepository.findLockedByOrderId`, `PESSIMISTIC_WRITE`). The new transaction needs a second
  connection (review R-2).
- Processors (`OrderCreateCommandProcessor`, `ExecutionCommandProcessor`,
  `ExecutionLifecycleCommandProcessor`, the lifecycle processor) are `@Transactional` (REQUIRED)
  and join. `PipelineResults.markRollbackOnly` marks a refusal through the processor's own
  `TransactionAspectSupport` status. That marks the shared transaction rollback-only globally.
- **Connections, measured from the libraries in use** (spring-orm 7.0.8, hibernate-core 7.4.1):
  - `HibernateJpaVendorAdapter` sets `hibernate.connection.handling_mode` to
    `DELAYED_ACQUISITION_AND_HOLD`. A Hibernate session keeps its connection from first use until
    the EntityManager closes.
  - Kafka listener and scheduled jobs: the transaction's EntityManager is created by
    `JpaTransactionManager` and closed when the transaction ends, so the connection goes back then.
  - REST: `spring.jpa.open-in-view` is on (Boot's default, its WARN is in every test log). The
    request's EntityManager lives until the response, and so does its connection.
  - `JpaTransactionManager` treats a transaction as existing only when the bound holder is
    transaction-active. So `REQUIRES_NEW` with **no** active transaction starts a plain new
    transaction on the bound open-in-view EntityManager, on the connection it already holds. It
    suspends and opens a second EntityManager, and a second connection, only when a transaction is
    active.
  - On rollback of a pre-bound EntityManager, `JpaTransactionManager.doRollback` clears it, so no
    entity of the rolled-back command can be flushed by a later transaction on it.
- Pool exhaustion today (SPEC-0136, D6): the `@Transactional` proxy fails with
  `CannotCreateTransactionException` before the method body runs, so no row and no second wait.
- Closest example: `CommandLogWriter`'s own `TransactionTemplate`, and `RetentionJob` and
  `EventLogReconciler`, which build a `TransactionTemplate` from the injected
  `PlatformTransactionManager`.
- Read: `domain/model/command-log.md`, `architecture/patterns/transaction-handling.md` (Outcomes,
  Bounded waits), `framework/exception-handling.md`, review R-2.

## Approach

`CommandDispatcher` starts and ends the command's transaction itself with a `TransactionTemplate`
(propagation REQUIRED, the same as the annotation it replaces). Inside the template it only *decides*
the outcome. It writes the `REFUSED` or `FAILED` row after `execute` has returned, when the
transaction has rolled back and, outside open-in-view, its connection is back in the pool.

```java
@Transactional removed from dispatch

public CommandDispatch dispatch(Command command, CommandOrigin origin) {
    CommandOrigin outer = CommandContext.bind(origin);
    try {
        Attempt attempt = runInTransaction(command, origin);   // the transaction has ended here
        return logged(command, origin, attempt);                // REFUSED / FAILED written now
    } finally {
        CommandContext.restore(outer);
    }
}

/** What happened inside the transaction: an outcome, or the exception that ended it. */
private record Attempt(CommandDispatch outcome, RuntimeException failure) {}

private Attempt runInTransaction(Command command, CommandOrigin origin) {
    Attempt[] decided = new Attempt[1];
    try {
        transaction.executeWithoutResult(status -> {
            try {
                CommandDispatch outcome = route(command, origin);
                if (outcome instanceof CommandDispatch.Applied applied) {
                    commandLog.applied(command, origin, applied.orderId(), applied.eventVersion());
                    flush();                                     // unchanged, SPEC-0136
                } else {
                    status.setRollbackOnly();                    // refused or unsupported
                }
                decided[0] = new Attempt(outcome, null);
            } catch (RuntimeException e) {
                status.setRollbackOnly();
                decided[0] = new Attempt(null, e);
            }
        });
    } catch (RuntimeException e) {
        Attempt attempt = decided[0];
        if (attempt == null || attempt.outcome() instanceof CommandDispatch.Applied) {
            throw e;        // could not begin (no connection), or the commit of an applied command failed: no row, as today
        }
        if (attempt.failure() != null) {
            attempt.failure().addSuppressed(e);                  // the rollback failed after a failure: still log the failure
            return attempt;
        }
        logRefusal(command, origin, attempt.outcome());          // the rollback failed after a refusal: still log the refusal
        throw e;                                                 // and answer the rollback's failure, as the proxy did
    }
    return decided[0];
}

private CommandDispatch logged(Command command, CommandOrigin origin, Attempt attempt) {
    if (attempt.failure() != null) {
        commandLog.failed(command, origin, orderIdOf(command), reasonOf(attempt.failure()));
        throw attempt.failure();
    }
    switch (attempt.outcome()) {
        case CommandDispatch.Applied applied -> { }               // logged in the transaction
        case CommandDispatch.Refused refused -> commandLog.refused(command, origin, refused.orderId(), refused.reason());
        case CommandDispatch.Unsupported u   -> commandLog.refused(command, origin, u.orderId(), u.message());
    }
    return attempt.outcome();
}
```

- Inside the callback an exception is caught, recorded and the status marked rollback-only, and
  the callback returns normally. So the template ends with a quiet rollback: the status is *locally*
  rollback-only, so `commit` rolls back without `UnexpectedRollbackException`, even when a
  participating processor has already marked the transaction globally rollback-only. The same
  happens for a refusal. The original exception is then rethrown unchanged (same type, same
  instance), so REST answers, Kafka classification and the jobs' `catch` blocks see what they see
  today.
- `markRollbackOnly()` (via `TransactionAspectSupport`) is deleted from the dispatcher: the
  template's `status` is used instead. `PipelineResults.markRollbackOnly` in the processors is
  unchanged; it still finds the processor's own `@Transactional` status.
- **Constructor.** `CommandDispatcher` takes a `PlatformTransactionManager` and builds the
  template (`new TransactionTemplate(transactionManager)`), like `CommandLogWriter`. It is
  `@RequiredArgsConstructor` today. It gets an explicit constructor because the template is derived.
- **`CommandLogWriter` is unchanged in behaviour.** Its `REQUIRES_NEW` template is now called with
  no active transaction, so it begins a fresh transaction:
  - Kafka and jobs: on a new EntityManager and a connection the pool has back;
  - REST: on the open-in-view EntityManager and the connection the request already holds.
  - Only its Javadoc changes ("after the command's transaction has ended").
- **A caller that has its own transaction** (none in production or tests): REQUIRED joins it; a
  refusal or failure marks it rollback-only through the participating status. The writer's
  `REQUIRES_NEW` then suspends it and uses a second connection, exactly as today. So nothing changes
  for such a caller (D3).

Map of What Changes:

| Proposal bullet | Where |
|---|---|
| One connection per refused or failed command | `runInTransaction` ends the transaction before `logged` writes the row |
| Order lock released before the row is written | Rollback in `TransactionTemplate.execute` precedes `commandLog.refused/failed` |
| Row written with a pool of one connection | Follows from the two above. REST: same EntityManager and connection. Kafka: the connection is back in the pool |
| Applied unchanged | `applied` + `flush()` stay inside the callback |
| No connection: no row, one wait | Exception from `execute` with no decision recorded is rethrown without logging |

## Contract Changes

None — no API, schema or message changes. The answers of every entry point are unchanged.

## Data & Persistence

None — no schema change. The same `command_log` rows are written; a `REFUSED` or `FAILED` row is
now inserted after the command's rollback instead of before it. Locking is unchanged: the order lock
is taken as before and released sooner.

## Events & Messaging

None — no event, outbox row or topic changes. A refused or failed command still leaves no event or
outbox row; Kafka acknowledge, retry and dead-letter decisions are made by the listener and error
handler from the same outcome or exception.

## Domain, State & Orchestration

None — no state transitions, tasks or validation rules change. Refusal messages and error responses
are unchanged.

## Alternatives & Decisions

> **Revised 2026-12-17 after the independent review.** D5 now also covers a failed rollback after
> a refusal (the `REFUSED` row is still written), with the unit test
> `CommandDispatcherTest#rollbackFailureAfterARefusalStillLogsTheRefusal`. AC-1's test uses the
> proposal's `OrderAcceptCmd`, and its Kafka variant asserts that the refusal was acknowledged.
> Wording in `kafka-messaging.md` and `oms-core/README.md` is brought in line.

- **D1 — The dispatcher runs the transaction with a `TransactionTemplate` and logs after it.** The
  review's suggestion.
  - Rejected: write the row through `TransactionSynchronization.afterCompletion`. Spring
    forbids starting new transactional work on the resource in `afterCompletion`, the order of
    synchronizations is harder to reason about, and the exception path would still need the template.
  - Rejected: a second `@Transactional` bean that the dispatcher calls (inner bean transactional,
    outer not). It is the same split with one more class and a self-invocation trap.
- **D2 — Exceptions are caught inside the callback and rethrown after the rollback**, rather than
  letting the template roll back on exception and catching outside. With the catch inside, an
  exception from `execute` itself means only one of three things: it could not begin, a commit
  failed, or a rollback failed. That is what lets D4 and D5 tell them apart without inspecting
  exception types.
- **D3 — Keep REQUIRED, not NEVER.** A caller in its own transaction keeps today's behaviour (two
  connections) instead of failing. No such caller exists; refusing one loudly (NEVER) was the
  alternative. It was rejected because it would turn a harmless use into an error and gains
  nothing today.
- **D4 — No row when the transaction cannot begin or an applied command's commit fails.** Unchanged
  from today (SPEC-0136 D6; command-log page "two cases leave no row"). A commit failure may
  even have committed (connection lost after `COMMIT` was sent), so a `FAILED` row could be false.
- **D5 — A failed rollback still logs the command's outcome.** Today the row was written before the
  rollback, so it existed in this case too.
  - After a failure: the `FAILED` row is written and the original exception is rethrown with the
    rollback's exception added as suppressed.
  - After a refusal (revised after the independent review, 2026-12-17): the `REFUSED` row is
    written and the rollback's exception is thrown, as the `@Transactional` proxy threw it before.
    The caller gets an error, not the refusal, because the transaction's end is unknown.
- **D6 — Leave open-in-view as it is.** Switching it off would also give one connection per
  REST command, but it changes every query endpoint's lazy loading. Under it, the row is written on
  the request's held connection (see Context), so R-2 is fixed without it.
- **D7 — `CommandLogWriter` keeps `REQUIRES_NEW`.** With no active transaction it is equivalent to
  REQUIRED. It still protects the row for a caller with its own transaction (D3).

No new dependency, no build change.

## Risks & Mitigations

- **The connection analysis is wrong for some path**, and a second connection is still taken.
  Mitigation: AC-1 and AC-2 run with a pool of exactly one connection over REST (open-in-view) and
  over Kafka. A second connection would wait the connection timeout and the row would fail, which
  the tests assert against (time, row present, `write_failures` unchanged).
- **`UnexpectedRollbackException`** if the status were not marked locally. Mitigation: every
  non-applied path calls `status.setRollbackOnly()`. A unit test asserts that the template's
  rollback is quiet with a processor that marked the transaction globally rollback-only, and the
  integration tests of refused commands cover the real manager.
- **A pool of one in the test** may be briefly held by the outbox relay or the reconciler.
  Mitigation: the test's isolated context sets a connection timeout of 2 s. The bounds asserted
  (2 s for AC-1) leave room for that without allowing the 2 s second wait plus work, and the
  `write_failures` assertion catches a second wait regardless of timing.
- **Behaviour change in the jobs' and listener's exception handling.** Mitigation: the same exception
  instance is rethrown; existing tests of the listener, the error policy and the jobs run unchanged
  (AC-7).
- **Rows now appear slightly later.** Callers do not read their own row inside the dispatch, so this
  is not observable beyond timing.

## Test Strategy

New isolated integration class `CommandLogOneConnectionIntegrationTest`
(`oms-core/src/test/java/org/example/oms/integration/`), extending `AbstractFillFlowIntegrationTest`.
It has its own world through `isolate("onepool", "commands-one-pool")` and consumer group
`oms-one-pool`, with:
- `spring.datasource.hikari.maximum-pool-size=1` and `minimum-idle=1`;
- `DB_CONNECTION_TIMEOUT_MS=2000` and `DB_LOCK_TIMEOUT_MS=500`.

The lock holder is a plain JDBC connection outside the pool, as in `LockTimeoutIntegrationTest`.
`CommandLogWriter` is a `@MockitoSpyBean` in this class only, to observe the moment of the write.

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration | `CommandLogOneConnectionIntegrationTest#refusedRestCommandIsLoggedOnOneConnection` | Pool of 1: an `OrderAcceptCmd` for a `LIVE` order answers `400` with the rules' refusal (its message carries the `REFUSED` row's reason; the rules do not depend on the pool), in under 2 s; exactly one `REFUSED` row for its `commandId`; `oms.command_log.write_failures` unchanged. Also over Kafka: `#refusedKafkaCommandIsLoggedOnOneConnection`, with one `REFUSED` row, acknowledged (`oms.commands.consumed{outcome=refused}` grows) and write failures unchanged |
| AC-2 | integration | `CommandLogOneConnectionIntegrationTest#failedRestCommandIsLoggedOnOneConnection` | Pool of 1, the order's row locked by the outside session: REST fill answers `409`, `$.retryable` true, in under lock limit + 2 s; one `FAILED` row for its `commandId` whose reason names the lock; write failures unchanged; no execution |
| AC-3 | integration + unit | `CommandLogOneConnectionIntegrationTest#orderIsUnlockedWhenTheRowIsWritten` | The spy intercepts `refused` and `failed`. At the call it records `TransactionSynchronizationManager.isActualTransactionActive()` (must be false) and runs `select order_id from orders where order_id = ? for update nowait` on an outside connection, which must succeed; it rolls that back and then calls the real method. Cases: a refused REST command, a refused Kafka command, and a failed REST fill: the outside session holds `lock table order_execution_projection in exclusive mode`, so the fill locks its order, then fails at the dispatcher's flush with a lock timeout (`FAILED`, `409`), as in `LockTimeoutIntegrationTest#fillDuringAProjectionRebuildIsRetriedNotDeadLettered` |
| AC-3 | unit | `CommandDispatcherTest#refusedRowIsWrittenAfterTheTransactionEnded`, `#failedRowIsWrittenAfterTheTransactionEnded` | `PlatformTransactionManager` mock: `InOrder` shows `rollback(status)` (refused, failed) before `log.refused` / `log.failed`; `commit` with `applied` inside for an applied command |
| AC-4 | integration | `CommandLogKafkaIntegrationTest#refusedKafkaCommandIsAcknowledgedAndLogged`, `#fillForUnknownOrderIsDeadLetteredAndLoggedFailed` (existing); `VenueFactRefusalIntegrationTest` (existing, SPEC-0135); `LockTimeoutIntegrationTest#fillBehindAHeldLockIsRetriedAndAppliedOnce` (existing: one `FAILED` row per attempt, no state) | Outcomes unchanged under the new dispatcher, with the default pool |
| AC-5 | integration | `PoolAndStatementTimeoutIntegrationTest#noConnectionFailsFastAndIsRetried` (existing, bound tightened) | All connections taken: REST `5xx` in under connection timeout + 1 s (was + 2 s), resolved exception `CannotCreateTransactionException`, no command-log row, `write_failures` unchanged. Unit: `CommandDispatcherTest#noRowWhenTheTransactionCannotBegin` (template's `getTransaction` throws: rethrown, `log` untouched) |
| AC-6 | unit + integration | `CommandDispatcherTest#appliedLifecycleCommandIsLoggedWithItsEventVersion`, `#lockTimeoutAtTheFlushIsAConcurrencyFailure`, `#otherFailureOfTheFlushKeepsItsType` (existing, adapted to the transaction manager mock); new `#commitFailureOfAnAppliedCommandLeavesNoRow`, `#rollbackFailureStillLogsTheFailure`, `#rollbackFailureAfterARefusalStillLogsTheRefusal`, `#refusalAfterAGlobalRollbackOnlyRollsBackQuietly`; `CommandLogIntegrationTest#appliedRestCommandIsLogged`, `#failureAfterApplyingIsLoggedFailed` (existing) | Applied: row via `applied` inside the transaction, commit, no `refused`/`failed`; a flush failure: one `failed`, rolled back; commit failure: rethrown, no row; rollback failure after a failure: `failed` written, original rethrown with the rollback's exception suppressed; after a refusal: `refused` written, the rollback's exception thrown |
| AC-7 | all | `./gradlew check` in oms-core (`spec verify`) | Whole suite passes; no existing test weakened |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract touched |
| P-02 | Specification before code, generated models only | n/a | No API or schema change |
| P-03 | Never edit generated code | comply | Only hand-written classes and tests change |
| P-04 | Contracts evolve compatibly | n/a | No contract touched |
| P-05 | Every state change is recorded in the event log | comply | No state change added; refused and failed commands still roll back whole before their row is written |
| P-06 | Kafka only through the transactional outbox | comply | No publishing code touched |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change |
| P-08 | Concurrency and idempotency are explicit | comply | The order lock is released before the audit row is written (AC-3); duplicates are still refused and logged once (AC-1, existing duplicate tests) |
| P-09 | Commands and queries stay separate | comply | Command path only |
| P-10 | State transitions go through the state machine and task pipeline | comply | Processors and pipelines untouched; only the transaction boundary around them moves into the dispatcher |
| P-11 | Layering and conventions | comply | Same class and package; `TransactionTemplate` from the injected `PlatformTransactionManager`, as `CommandLogWriter`, `RetentionJob`, `EventLogReconciler` |
| P-12 | Jackson 3 only | n/a | No JSON code |
| P-13 | Errors and validation follow the framework specs | comply | The same exception instance reaches each entry point; answers unchanged (AC-4, AC-7) |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Test Strategy above. The one-connection tests are written first and are expected to fail on today's dispatcher (second connection: 2 s wait, write failure) |
| P-15 | Observability | comply | Same rows, same `oms.command_log.write_failures`, same log lines; no new metric needed |
| P-16 | Security | n/a | No security-relevant code or data |
| P-17 | Simplicity and dependencies | comply | One class changed, no new class in main, no dependency or build change (D1, D7) |
| P-18 | Modules build standalone | comply | oms-core only |
| P-19 | Documentation follows behaviour | comply | Pages below |

## Knowledge Base Updates

- `domain/model/command-log.md` — "How it is written": refused and failed rows are written after
  the command's transaction has rolled back, on one connection (no second one while the order is
  locked); the cases that leave no row are unchanged.
- `architecture/patterns/transaction-handling.md` — Outcomes table (Refused, Failed rows) and the
  transaction boundary: `CommandDispatcher` runs the command in a `TransactionTemplate`; the
  connection and lock rules under open-in-view.
- `framework/exception-handling.md` — only if a passage describes the refused/failed write as
  happening inside the command's transaction (check during implementation).
- `log.md` — R-2 closed (SPEC-0137).
- `architecture/patterns/kafka-messaging.md` — "Dispatch in one transaction": the APPLIED row is in the transaction; a REFUSED or FAILED row is written after it rolls back (added after the review).
- `oms-core/README.md` — the dispatcher paragraph in the order begin, decide, end, then write the REFUSED or FAILED row (added after the review).
