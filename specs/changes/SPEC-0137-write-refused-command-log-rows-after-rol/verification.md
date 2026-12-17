# Verification — SPEC-0137: Write refused command log rows after rollback

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Every test below ran in the `spec verify` run of 2026-12-17 14:21 UTC (`evidence/oms-core-1.log`,
`./gradlew check`). Its JUnit report is in `oms-core/build/test-results/test` or
`oms-core/build/test-results/integrationTest`, with no failure, error or skip in any class named
here. `CommandLogOneConnectionIntegrationTest` runs in a world of its own (database, command topic,
consumer group). Its connection pool has exactly one connection (connection timeout 2 s, lock limit
500 ms), and the `CommandLogWriter` is a spy that observes the moment of each write.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Pool of one: a refused REST command gets its refusal within 2 s, one `REFUSED` row, no write failure | `CommandLogOneConnectionIntegrationTest#refusedRestCommandIsLoggedOnOneConnection`: an `OrderAcceptCmd` for a `LIVE` order answers `400` in under 2 s. Its message contains the `REFUSED` row's reason ("ACCEPT not allowed …"; the rules do not depend on the pool). Exactly one `REFUSED` row; `oms.command_log.write_failures` unchanged. Also over Kafka, `#refusedKafkaCommandIsLoggedOnOneConnection`: `oms.commands.consumed{outcome=refused}` grows by exactly 1 (acknowledged), and after a quiet window there is still exactly one `REFUSED` row; no write failure. Seen failing before the change: 2.07 s and a lost row (REST), no row within a minute (Kafka) | PASS |
| AC-2 | Pool of one, order locked elsewhere: REST fill answers 409 retryable within lock limit + 2 s, one `FAILED` row naming the lock, no write failure | `#failedRestCommandIsLoggedOnOneConnection`: `409`, `$.retryable` true, under 2.5 s; one `FAILED` row whose reason contains "lock"; no execution; write failures unchanged. Seen failing before: 2.53 s and the row lost | PASS |
| AC-3 | When the `REFUSED` or `FAILED` row is written, no transaction is open and the order can be locked with `NOWAIT` | `#orderIsUnlockedWhenTheRowIsWritten`: at the spy's call, `isActualTransactionActive()` is false. On an outside connection, `select … for update nowait` on the order succeeds. Covered for a refused REST command, a refused Kafka command and a failed REST fill: the fill locks its order, then fails at the flush behind an exclusive lock on the projection table. Seen failing before: a transaction was active and the probe got 55P03. Unit: `CommandDispatcherTest#refusedRowIsWrittenAfterTheTransactionEnded`, `#failedRowIsWrittenAfterTheTransactionEnded` (the transaction ends rolled back before `refused` or `failed`; one transaction only) | PASS |
| AC-4 | Kafka outcomes as before: refused acknowledged (or venue fact dead-lettered), failed retried with one `FAILED` row per attempt, nothing left behind | Existing tests, unchanged, with the new dispatcher and the default pool: `CommandLogKafkaIntegrationTest#refusedKafkaCommandIsAcknowledgedAndLogged`, `#fillForUnknownOrderIsDeadLetteredAndLoggedFailed`; `VenueFactRefusalIntegrationTest` (8 tests, SPEC-0135); `LockTimeoutIntegrationTest#fillBehindAHeldLockIsRetriedAndAppliedOnce` (every attempt `FAILED`, nothing applied while the lock is held, applied once after it) | PASS |
| AC-5 | All connections in use: REST 5xx within connection timeout + 1 s, no row, no write failure | `PoolAndStatementTimeoutIntegrationTest#noConnectionFailsFastAndIsRetried`, bound tightened from + 2 s to + 1 s: 5xx, resolved exception `CannotCreateTransactionException`, `write_failures` unchanged, the Kafka command applied once afterwards with `APPLIED` as its only row. Unit: `CommandDispatcherTest#noRowWhenTheTransactionCannotBegin` (the same exception rethrown, the writer and the processor untouched) | PASS |
| AC-6 | Applied: change and `APPLIED` row commit together; a flush failure still leaves one `FAILED` row and no change | `CommandDispatcherTest#appliedRowIsWrittenInsideTheTransaction` (`applied`, then flush, then commit, not rollback-only), `#appliedLifecycleCommandIsLoggedWithItsEventVersion`, `#lockTimeoutAtTheFlushIsAConcurrencyFailure`, `#optimisticConflictAtTheFlushIsAConcurrencyFailure`, `#otherFailureOfTheFlushKeepsItsType`, `#commitFailureOfAnAppliedCommandLeavesNoRow`, `#rollbackFailureStillLogsTheFailure`, `#rollbackFailureAfterARefusalStillLogsTheRefusal`, `#refusalAfterAGlobalRollbackOnlyRollsBackQuietly`; `CommandLogIntegrationTest#appliedRestCommandIsLogged`, `#failureAfterApplyingIsLoggedFailed` | PASS |
| AC-7 | The existing oms-core suite passes, no test weakened | `./gradlew check` exit 0: 1,268 unit and web-mvc tests in 158 classes (4 skipped: the load and profile runner tests, unrelated) and 541 integration tests in 113 classes, no failure or error. Changes to existing tests: one bound tightened (AC-5); `CommandDispatcherTest`, `CommandListenerTest` and `CommandControllerWebMvcTest` pass a transaction manager to the dispatcher's new constructor | PASS |

## Goal Assessment

The goal: "A refused or failed command uses one database connection, not two. The dispatcher runs
the command in a TransactionTemplate and writes the REFUSED or FAILED command-log row after that
transaction has ended, so the order lock is released first and a nearly used-up pool cannot make
refusing threads wait on each other. Closes R-2."

- **One connection, not two.** Shown with a pool of exactly one connection, where a second
  connection cannot be had: a refused command over REST and over Kafka, and a failed command over
  REST, all write their row (AC-1, AC-2). Before the change they waited the full connection timeout
  and lost the row.
  - REST works on one connection because of how the libraries behave, not because of anything this
    change adds. Spring keeps a Hibernate connection until the EntityManager closes, and
    open-in-view keeps that EntityManager for the whole request. The log write starts after the
    rollback, with no transaction active, so it runs on that same EntityManager and connection. The
    independent review confirmed this against the spring-orm 7.0.8 sources.
- **TransactionTemplate, row after the transaction ended.** `CommandDispatcher` no longer has
  `@Transactional`. It begins and ends the transaction with a `TransactionTemplate` and writes the
  `REFUSED` or `FAILED` row in `logged(…)` after `execute` returns.
- **Order lock released first.** At the moment of the write another session can lock the order with
  `NOWAIT`, and no transaction is open (AC-3).
- **Refusing threads cannot wait on each other.** A thread now never holds a connection while
  waiting for another one. The no-connection case still waits once and writes nothing (AC-5).
- **Closes R-2.** `log.md` records it.

Side effects and limits:

1. **A REST answer's timing changes, the rows do not.** The row now appears a moment after the
   rollback instead of a moment before it.
2. **Three cases keep their earlier behaviour, now explicit in the code:**
   - a command that gets no connection leaves no row;
   - an applied command whose commit fails leaves no row (it may have committed);
   - a failed rollback still logs the command's outcome: a failure is rethrown with the rollback's
     error attached, and a refusal answers with the rollback's error.
3. **A caller that dispatches inside a transaction of its own** would still use two connections, as
   before (design D3). No caller does.
4. **Open-in-view stays on** (D6). The connection argument depends on it for REST: if it is
   switched off, the EntityManager closes with the transaction, which also gives one connection.

## Policy Review

Against `git diff` of this ticket's files (the tree also holds SPEC-0152's spec files from another
session, not judged here).

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract touched |
| P-02 | Specification before code, generated models only | N/A | No API or schema change |
| P-03 | Never edit generated code | PASS | Only hand-written classes, tests and documentation changed |
| P-04 | Contracts evolve compatibly | N/A | No contract touched |
| P-05 | Every state change is recorded in the event log | PASS | No state change added; a refused or failed command still rolls back whole (AC-4: nothing left behind) |
| P-06 | Kafka only through the transactional outbox | PASS | No publishing code touched; outbox rows still commit only with an applied command |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change |
| P-08 | Concurrency and idempotency are explicit | PASS | The order lock is released before the audit write (AC-3); duplicates and redeliveries are still refused once and acknowledged (AC-1 Kafka, AC-4) |
| P-09 | Commands and queries stay separate | PASS | Command path only |
| P-10 | State transitions go through the state machine and task pipeline | PASS | Processors and pipelines untouched; only the transaction boundary around them moved into the dispatcher |
| P-11 | Layering and conventions | PASS | Same class and package; `TransactionTemplate` from the injected `PlatformTransactionManager`, as in `CommandLogWriter`, `RetentionJob` and `EventLogReconciler`. A test helper `NoTransactions` replaces three inline mocks |
| P-12 | Jackson 3 only | N/A | No JSON code |
| P-13 | Errors and validation follow the framework specs | PASS | Every entry point receives the same exception instance as before (`assertSame` in the unit tests); answers unchanged (AC-4, AC-7) |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Table above. Seen failing first: the four one-connection tests (recorded in `tasks.md`), the new unit tests (first as a compile failure, then green), `rollbackFailureAfterARefusalStillLogsTheRefusal`. `refusalAfterAGlobalRollbackOnlyRollsBackQuietly` was checked by removing the refusal's rollback mark: it failed with `UnexpectedRollbackException`, and the file was restored |
| P-15 | Observability | PASS | Same rows, same `oms.command_log.write_failures` counter, same log lines; nothing new needed |
| P-16 | Security | N/A | No security-relevant code or data |
| P-17 | Simplicity and dependencies | PASS | One main class changed (plus a Javadoc); no new main class, dependency or build change. The policy check reported no warnings |
| P-18 | Modules build standalone | PASS | oms-core only; `./gradlew check` there, exit 0 |
| P-19 | Documentation follows behaviour | PASS | `domain/model/command-log.md`, `architecture/patterns/transaction-handling.md` (boundary, Outcomes, one connection per command), `architecture/patterns/kafka-messaging.md` (rule 3), `oms-core/README.md` (dispatcher), `log.md` (R-2 closed). `framework/exception-handling.md` does not describe the write's timing, so it needs no change |

## Independent Review

By the `spec-reviewer` agent, read-only, two rounds. It read the spring-orm 7.0.8 sources to check
the connection argument.

**Round 1: GOAL MET, on condition of a green verify run.** It confirmed:
- the connection argument (`DELAYED_ACQUISITION_AND_HOLD`; open-in-view; `REQUIRES_NEW` with no
  active transaction reuses the pre-bound EntityManager);
- that no entry point runs `dispatch` inside a transaction;
- the quiet rollback after a global rollback-only, and that the same exception instance is
  rethrown to every entry point;
- that `JpaTransactionManager.doRollback` clears a pre-bound EntityManager, so nothing from a
  rolled-back command can be flushed with its `REFUSED` row.

| # | Severity | Finding | Resolution |
|---|---|---|---|
| 1 | minor | If the rollback after a refusal failed, no `REFUSED` row was written; the old order wrote it before the rollback | Fixed: design reopened, D5 extended; the dispatcher logs the refusal and throws the rollback's error; `CommandDispatcherTest#rollbackFailureAfterARefusalStillLogsTheRefusal` (seen failing first) |
| 2 | minor | AC-1's test used a cancel request instead of the proposal's `OrderAcceptCmd`, and the Kafka variant did not show the refusal was acknowledged | Fixed: `OrderAcceptCmd`; the Kafka test asserts the `refused` counter grows by exactly 1 and one row after a quiet window |
| 3 | minor | The same inline no-op transaction-manager mock pasted three times | Fixed: `NoTransactions.manager()` |
| 4 | minor | `kafka-messaging.md` rule 3 said the outcome is recorded "all in one database transaction" | Fixed: the `APPLIED` row commits with the change; a `REFUSED` or `FAILED` row is written after the rollback |
| 5 | minor | `oms-core/README.md` said the dispatcher checks the role and writes the row before opening the transaction | Fixed: the controller checks the role; the order of begin, decide, end and write as it now is |

**Round 2: GOAL MET, on condition of a green verify run.** All five findings resolved, nothing new.
The condition is met by the run below.

## Automated Evidence

`evidence/last-run.json`, run at 2026-12-17 14:21 UTC, result `pass`, modules oms-core and
oms-knowledge-base. An earlier run was stopped by hand, before any result, to apply the review's
findings.

| Module | Command | Exit | Log |
|---|---|---|---|
| — | policy check (changes since main, merge-base dd5bbc0e) | PASS, 0 errors, 0 warnings | `last-run.json` |
| oms-core | `./gradlew check` (1,039 s) | 0 | `evidence/oms-core-1.log` |
| oms-knowledge-base | `node ../tools/okf-check/okf-check.mjs .` | 0 | `evidence/oms-knowledge-base-1.log` |
| oms-knowledge-base | `npm --prefix ../tools/okf-check test` | 0 | `evidence/oms-knowledge-base-2.log` |
| oms-knowledge-base | `node ../tools/okf-check/check-kb-refs.mjs ..` | 0 | `evidence/oms-knowledge-base-3.log` |
| oms-knowledge-base | `node ../tools/docs-check/docs-check.mjs --root ..` | 0 | `evidence/oms-knowledge-base-4.log` |
| oms-knowledge-base | `npm --prefix ../tools/docs-check test` | 0 | `evidence/oms-knowledge-base-5.log` |

- oms-core test reports of that run: 1,268 unit and web-mvc tests in 158 classes (4 skipped),
  541 integration tests in 113 classes; no failure or error.
- Cited classes in that run: `CommandDispatcherTest` 35, `CommandListenerTest` 47,
  `CommandControllerWebMvcTest` 27, `CommandLogOneConnectionIntegrationTest` 4,
  `PoolAndStatementTimeoutIntegrationTest` 5, `CommandLogIntegrationTest` 5,
  `CommandLogKafkaIntegrationTest` 5, `VenueFactRefusalIntegrationTest` 8,
  `LockTimeoutIntegrationTest` 7; none failed, errored or skipped.
- okf-check reports 105 warnings, all `OMS-DRIFT`. They come from the maintainer's commit dd5bbc0,
  which postdates many pages; none is an error, and none is on a page this ticket changed.

## Follow-ups

- **Open-in-view.** Boot warns that it is on by default. Switching it off would make every
  EntityManager transaction-scoped, which also keeps one connection per command. It changes how
  query endpoints load lazily, so it would be a ticket of its own.
- **A separate connection budget for REST and Kafka** (review R-3's suggestion) stays out of scope;
  SPEC-0138 takes the price call out of the create transaction.

## Verdict

Verdict: GOAL MET
