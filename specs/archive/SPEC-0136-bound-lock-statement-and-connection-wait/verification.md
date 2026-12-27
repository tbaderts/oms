# Verification — SPEC-0136: Bound lock, statement and connection waits

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Every test below ran in the `spec verify` run of 2026-12-17 12:38 UTC (`evidence/oms-core-1.log`,
`./gradlew check`). Its JUnit report is in `oms-core/build/test-results/test` (unit) or
`oms-core/build/test-results/integrationTest`, with no failure, error or skip in any class named
here. The integration classes run against PostgreSQL and Kafka in Testcontainers, through the real
listener, error handler, REST advice and connection pool. `LockTimeoutIntegrationTest` and
`PoolAndStatementTimeoutIntegrationTest` each have a context, database and command topic of their
own, with limits set through the environment variable names.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Default sessions answer 3 s, 30 s, 1 min and the pool timeout is 5 s; each of the four follows its environment variable | `DatabaseTimeoutDefaultsIntegrationTest#pooledSessionsCarryTheDefaults` (shared default context, which sets none of the four): `SHOW` answers `3s`, `30s`, `1min`; `HikariDataSource.getConnectionTimeout()` is 5000. `LockTimeoutIntegrationTest#sessionsCarryTheConfiguredLimits`: `DB_LOCK_TIMEOUT_MS=500` and `DB_IDLE_IN_TRANSACTION_TIMEOUT_MS=4000` give `500ms` and `4s`. `PoolAndStatementTimeoutIntegrationTest#poolCarriesTheConfiguredLimits`: `DB_STATEMENT_TIMEOUT_MS=1000` gives `1s`, `DB_CONNECTION_TIMEOUT_MS=500` gives a Hikari timeout of 500. Also `DatabaseTimeoutDefaultsIntegrationTest#theLimitsSurviveAReset` | PASS |
| AC-2 | A fill behind an order row lock held longer than the retry window: `FAILED` rows, no `REFUSED` row, no execution, no dead letter; applied once after release | `LockTimeoutIntegrationTest#fillBehindAHeldLockIsRetriedAndAppliedOnce`: a JDBC session outside the pool holds `select … for update` on the order's row; the fill is sent on the command topic; the test waits until the command log's attempts span more than `kafka.error-policy.retry-for` plus one second; then every row of the command is `FAILED` with a reason naming the lock, no execution, no record under the order's key on `<command topic>.oms-core.DLT`. After the holder rolls back: one execution, outcomes end in `APPLIED`, exactly one `APPLIED` row, no `REFUSED` row, still no dead letter, `oms.commands.consumed{outcome=failed}` grew by at least 2. Seen failing with the lock limit set to 0. `#fillDuringAProjectionRebuildIsRetriedNotDeadLettered` shows the same for a lock the fill meets at the dispatcher's flush (the projection table, locked as a rebuild locks it) | PASS |
| AC-3 | Fill and `OrderCancelRequestCmd` over REST behind the lock: 409 `urn:oms:error:concurrent-modification`, `retryable: true`, within lock timeout + 2 s, nothing stored; both succeed after release | `LockTimeoutIntegrationTest#restAnswers409RetryableWhileTheLockIsHeld`: for each request status 409, `$.type` and `$.retryable` as required, answered in under 2.5 s (lock limit 500 ms); no execution, event count unchanged, state `LIVE`. After the holder rolls back the same two requests answer 2xx, one execution, two more events. `#fillDuringAProjectionRebuildIsRetriedNotDeadLettered`: the same 409 for a REST fill whose lock wait is at the flush (it answered 500 before the dispatcher's change; seen failing). `CommandDispatcherTest#lockTimeoutAtTheFlushIsAConcurrencyFailure`, `#optimisticConflictAtTheFlushIsAConcurrencyFailure`, `#otherFailureOfTheFlushKeepsItsType` | PASS |
| AC-4 | Account limit row locked: REST create 409 retryable within the bound, no order; Kafka create retried, not dead-lettered, exactly one order after release | `LockTimeoutIntegrationTest#createBehindALockedAccountLimit`: the outside session locks the account's `account_limit` row. REST create: 409 retryable in under 2.5 s, no order with that `clOrdId`. Kafka create: `FAILED` rows spanning more than the retry window plus one second, all naming the lock, no order, no dead letter under its key. After release: exactly one order with that `clOrdId`, one `APPLIED` row, no dead letter; the REST create, sent again, stores its order | PASS |
| AC-5 | A statement over the limit is cancelled (57014), the caller gets a `QueryTimeoutException`, the connection is usable afterwards, the error policy classifies it retryable | `PoolAndStatementTimeoutIntegrationTest#statementOverTheLimitIsCancelled`: `select pg_sleep(5)` through `JdbcTemplate` throws Spring's `QueryTimeoutException`, SQLSTATE `57014`, between 0.8 s and 3 s (limit 1 s), `ErrorClassifier.isRetryable` true. Through the `EntityManager` in a transaction: a `PersistenceException` caused by Hibernate's `QueryTimeoutException`, `57014`, retryable; the JPA dialect, which repositories apply, translates it to Spring's `QueryTimeoutException`, retryable. `select 1` then succeeds on both paths | PASS |
| AC-6 | A pooled session holding an order's row lock and idle is ended after the idle limit; the fill that arrived meanwhile is applied exactly once | `LockTimeoutIntegrationTest#idleSessionIsEndedAndTheCommandBehindItApplies`: a thread locks the order through `OrderRepository.findLockedByOrderId` in a pool transaction and then waits; its backend pid disappears from `pg_stat_activity` between 3.5 s and 7 s after the lock (limit 4 s); the fill sent meanwhile has `FAILED` rows first, then exactly one `APPLIED` row and one execution, no dead letter; the holder's transaction fails to commit; the pool serves `select 1` afterwards | PASS |
| AC-7 | Pool in use: REST 5xx within connection timeout + 2 s; a Kafka command is retried and applied exactly once after connections return | `PoolAndStatementTimeoutIntegrationTest#noConnectionFailsFastAndIsRetried`: the test takes every connection of the pool (size 6) and checks none is idle. REST fill: status 5xx in under 2.5 s (timeout 500 ms), and the exception the request resolved to is `CannotCreateTransactionException` with root cause `SQLTransientConnectionException`, so it is the pool that failed it. Kafka fill: `oms.commands.consumed{outcome=failed}` grows; after the connections are returned one execution (so the REST fill stored nothing), no dead letter, the command's only command-log row is `APPLIED`, and `oms.command_log.write_failures` is unchanged | PASS |
| AC-8 | Idle limit not above `kafka.outbox.drain-timeout-ms`: start-up fails naming both settings and values; the defaults start | `LockTimeoutIntegrationTest#startUpFailsWhenTheIdleLimitIsNotAboveTheDrainTimeout`: a second oms-core instance started on the same database and Kafka with idle 1500 ms and drain 2000 ms does not start; the root cause is an `IllegalStateException` containing `oms.database.idle-in-transaction-timeout-ms (1500 ms)` and `kafka.outbox.drain-timeout-ms (2000 ms)`. `DatabaseTimeoutGuardTest#refusesAnIdleLimitNotAboveTheDrainTimeout` (below, equal, and a longer drain), `#startsWithTheDefaults`, `#idleLimitIsNotCheckedWithoutTheRelay`, `#aLimitOfZeroIsAllowed`. The defaults start: every integration context of the run that sets no limit (537 integration tests in the run) | PASS |
| AC-9 | With a statement timeout of 1 s, a longer statement on the migration's connection completes | `PoolAndStatementTimeoutIntegrationTest#migrationsHaveNoStatementLimit` (pool statement limit 1 s): the `SpringLiquibase` bean's `DataSource` is not the pool; on a connection from it `SHOW statement_timeout` is `0`, `idle_in_transaction_session_timeout` is `0`, `lock_timeout` is `500ms`, and `select pg_sleep(1.5)` completes after more than 1 s. Seen failing with `MigrationConnection` switched off. `MigrationConnectionTest` (4 tests): the URL with and without a query string, the pool's credentials, and Liquibase's own URL and credentials when `spring.liquibase.*` sets them | PASS |
| AC-10 | Profile `query`: configured `statement_timeout` and connection timeout; a write still fails with 25006 | `QueryProfileIntegrationTest#sessionsAreReadOnlyAndBounded`: the query instance is started with `DB_STATEMENT_TIMEOUT_MS=7000` and `DB_CONNECTION_TIMEOUT_MS=1500`; its pool answers `7s`, `3s` (default lock limit), `1min`, Hikari timeout 1500, `default_transaction_read_only` `on`; an `INSERT` fails with SQLSTATE `25006`. `#writesAreRejectedAsReadOnly` (existing) still passes | PASS |

## Goal Assessment

The goal, part by part:

- **"No command waits without a bound."** Met for every wait of a command on the database: for a
  lock (AC-2, AC-3, AC-4), for a statement (AC-5), behind a session that stopped (AC-6) and for a
  connection (AC-7). What is deliberately not bounded, as the proposal's out-of-scope list says:
  - a transaction as a whole. Many statements, each under its limit, can still add up; PostgreSQL
    16 has no transaction timeout (17 has), and the proposal left it out;
  - sessions outside the pool: the leader's connection, the pool to the archive replica, `psql`.
    A `psql` session that holds an order's row no longer makes commands wait, but it makes them
    fail and retry until it ends; the runbook says how to find and end it.
- **"The pool's connections set lock_timeout (a few seconds), statement_timeout and
  idle_in_transaction_session_timeout, and the Hikari connection-timeout is well under 30 s."**
  Met: 3 s, 30 s, 60 s and 5 s by default (AC-1), also on the query service (AC-10). The limits
  are also protected against the two ways they could be lost without a sign: an `options`
  parameter in `DB_URL` or `spring.liquibase.url` (the driver would use it instead; the guard
  refuses it), and a lock limit at or above the statement limit (the guard refuses it).
- **"A lock timeout on the tree lock or on the account limit row is retried as a concurrency
  failure, as CommandBackOffs already intends, and a test shows it."** Met: AC-2 for the order
  lock, AC-4 for the account limit row, both held for longer than the retry window, which would
  have dead-lettered any failure that is not a concurrency failure.
  - One classification change was needed, and the independent review found it. A lock taken
    through a repository arrives as Spring's `CannotAcquireLockException`, but a lock wait at
    `CommandDispatcher`'s own flush (the projection's write, behind a rebuild's table lock)
    arrived as an untranslated `PessimisticLockException`: REST 500, and a dead letter after the
    retry window. `CommandDispatcher.flush()` now translates a concurrency failure of the flush;
    any other failure of the flush keeps its type (design D11).
  - The order in the tests has no parent, so the tree lock locks its own row. For a child order
    the tree lock first locks the root's row with the same repository query; that case has no
    test of its own.
- **"Closes R-4."** `log.md` records it.

What changed beyond the design the maintainer reviewed. The design was accepted at 10:55 and I
reopened it three times afterwards, each time with a dated note in `design.md`; none of the
revisions has had a human review:

1. The planned change to `CommandLogWriter` was dropped: a command that gets no connection fails
   before `dispatch` begins, so there is no second wait to avoid (D6). In its place, the guard
   refuses `options` in the database URL (D10).
2. After review round 1: the flush translation above (change 6, D11); `MigrationConnection` uses
   `spring.liquibase.url`, `user` and `password` when they are set; a WARN at start-up for a
   connection timeout of 0.
3. After review round 2: the projection rebuild lifts the statement limit for its own transaction
   (`SET LOCAL statement_timeout = 0`, after it has its table lock; D12), which is what the
   proposal said a longer job should do; the guard checks `spring.liquibase.url` too.

The guard's rule "lock limit below statement limit" is mine and not in the acceptance criteria.

Gaps and side effects the requester should know:

1. **REST answers 500, not 503,** for a cancelled statement and for an empty pool. A 503 needs a
   new problem type in the command API; the proposal left it out.
2. **A command that gets no connection leaves no command-log row.** Its transaction never begins
   (shown by AC-7's test), so there is nothing to write a row with. The listener's retry lines,
   the REST advice's ERROR line and `oms.commands.consumed{outcome="failed"}` are the trace.
3. **A pool that stays empty for longer than the retry window dead-letters commands.** No
   connection is not a concurrency failure, so it is retried for the window only. Same for a
   cancelled statement.
4. **ERROR lines while a lock is held.** A lock timeout inside a pipeline task (lifecycle commands
   and creates) is logged at ERROR by `TaskOrchestrator` on every attempt, while the Kafka retry
   listener logs WARN until the 120th. Left as it is on purpose (design D8); see Follow-ups.
5. **Creates of one account behind a slow create** now fail as retryable after 3 s where they
   waited. SPEC-0138 moves the price call out of that lock.
6. **A migration that cannot get a table lock within 3 s now fails start-up** where it waited
   without end. That is the intended behaviour (the proposal's resolved assumption), but it is new.
7. **The projection rebuild has no statement limit.** It still needs its table lock within 3 s.
   While it runs, fills for that table fail and retry (they waited before); TD-19 stays open.
8. **The idle limit's guard is a floor, not a guarantee, for the relay.** The guard compares it
   with the drain timeout; after a drain the relay can spend up to 10 s per failed row on a
   dead-letter send inside the same transaction. With the defaults (60 s against 30 s) there is
   room for three such rows. Documented in the guard's Javadoc and the transaction pattern.
9. **No test drives a command or a query-API request into a cancelled statement end to end.**
   AC-5 is shown on the pool's connections (JDBC and JPA) and through the error classifier; the
   REST 500 and the Kafka retry for it are the existing paths for any retryable data-access error.

None of these is a gap between the goal and the result; 1 and 4 are the ones worth a ticket.

## Policy Review

Against the files of this ticket in the working tree (nothing is committed; the tree also holds
SPEC-0133 to SPEC-0135 and other sessions' work, which is not judged here).

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract touched |
| P-02 | Specification before code, generated models only | N/A | No API or schema change; the 409 and 500 answers are existing ones |
| P-03 | Never edit generated code | PASS | Nothing under `build/generated` touched |
| P-04 | Contracts evolve compatibly | N/A | No contract touched |
| P-05 | Every state change is recorded in the event log | PASS | No state change added; a command that times out rolls back whole (AC-2, AC-3: no event, no execution) |
| P-06 | Kafka only through the transactional outbox | PASS | No publishing code; the relay is protected by the guard's idle-limit rule |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change. Liquibase now runs on its own connection, same changelog; the pool's URL and credentials unless `spring.liquibase.*` names its own |
| P-08 | Concurrency and idempotency are explicit | PASS | A lock wait ends as a concurrency failure, also at the dispatcher's flush; "applied exactly once" is asserted after every retry (AC-2, AC-4, AC-6, AC-7) |
| P-09 | Commands and queries stay separate | PASS | Configuration shared by both pools; no command code in the query path (AC-10) |
| P-10 | State transitions go through the state machine and task pipeline | PASS | No transition or step added |
| P-11 | Layering and conventions | PASS | `DatabaseTimeoutGuard` and `MigrationConnection` in `org.example.oms.config`, beside the existing guards, in their style; the flush translation is private to `CommandDispatcher` |
| P-12 | Jackson 3 only | N/A | No JSON code |
| P-13 | Errors and validation follow the framework specs | PASS | Existing problems only; `framework/exception-handling.md` describes the three failures |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Table above. Seen failing first: the guard test, the defaults test, the lock tests (limit 0), the migration test (class switched off), the rebuild-lock test and the dispatcher's lock-timeout test (before the flush translation), the rebuild test (57014 before `SET LOCAL`). Not seen failing on their own, and said so in `tasks.md`: the URL-options rule (written with its test), and the tests of AC-3 to AC-7 and AC-10, which exercise what the configuration of T-2 switched on and would hang or fail without it |
| P-15 | Observability | PASS | One INFO line with the four limits at start-up, WARN for each that is off; lock timeouts show as `FAILED` rows, the `failed` counter and the retry listener's lines; pool waits as Hikari's metrics. No new metric and no alert (note left on SPEC-0140). The runbook section says what to look at |
| P-16 | Security | PASS | No secret in the options string, the log line or the guard's messages (the URL is not printed). The migration connection uses the pool's credentials, or `spring.liquibase.user` and `password` when a deployment sets them. The policy check's P-16 warning on `MigrationConnection.java:38` is a false positive (a variable named `password` that carries the configured value; no literal) |
| P-17 | Simplicity and dependencies | PASS | No dependency, no build change: two small classes, YAML, a private method in `CommandDispatcher` and one statement in `ProjectionRebuilder`. A planned change to the command-log writer was dropped as unnecessary (design D6). The policy check's two P-17 warnings are about `docker-compose.yml` and `oms-core/build.gradle`, changed by SPEC-0133 |
| P-18 | Modules build standalone | PASS | oms-core only; `./gradlew check` there, exit 0 |
| P-19 | Documentation follows behaviour | PASS | Transaction Handling (new section "Bounded waits"), Exception Handling, Kafka Messaging, Observability (operator section), Projections (rebuild), Command Log, Command API, TD-19 in the debt register, `oms-core/README.md` (the four variables), `log.md` |

## Independent Review

By the `spec-reviewer` agent, read-only, three rounds. It reproduced its first blocking finding
with a test of its own before reporting it.

**Round 1 — NOT MET** (against the first complete implementation):

| # | Severity | Finding | Resolution |
|---|---|---|---|
| 1 | blocking | A lock timeout at `CommandDispatcher`'s flush is a raw `PessimisticLockException`: REST 500, and a fill behind a projection rebuild is dead-lettered after the retry window | Fixed: `CommandDispatcher.flush()` translates a concurrency failure of the flush (design change 6, D11). Tests: `LockTimeoutIntegrationTest#fillDuringAProjectionRebuildIsRetriedNotDeadLettered`, three `CommandDispatcherTest` methods |
| 2 | major | `domain/model/command-log.md` did not say that a command without a connection leaves no row | Fixed in the page |
| 3 | major | `domain/interfaces/command-api.md` and TD-19 described the old behaviour | Fixed in both |
| 4 | minor | The idle rule does not cover the relay's dead-letter sends after a drain | Documented as a floor (guard Javadoc, design risk, transaction pattern); not guarded. Gap 8 above |
| 5 | minor | A connection timeout of 0 (no bound) started without a warning | Fixed: WARN, documented, tested |
| 6 | minor | The design's audit of long-running jobs was wrong: the rebuild runs under the statement limit | Corrected in the design; in round 2 the rebuild got its own limit (D12) |
| 7 | minor | `spring.liquibase.url`, `user` and `password` were silently ignored | Fixed: used when set; `MigrationConnectionTest#usesLiquibasesOwnUrlAndCredentialsWhenSet` |
| 8 | minor | AC-7's test could pass for another reason, and did not take the whole pool | Fixed: asserts the resolved exception and takes every connection. Not added: an end-to-end test of a command into a cancelled statement (gap 9) |

**Round 2 — MET, on condition of a green verify run:**

| # | Severity | Finding | Resolution |
|---|---|---|---|
| 1 | major | `architecture/concepts/projections.md` still said fills wait during a rebuild | Fixed: the Rebuild section says what a fill and the rebuild do under the limits |
| 2 | minor | Statements in this document were out of date after round 1 | This document was rewritten after the final run |
| 3 | minor | D12 left the rebuild under the statement limit, where the proposal said a longer job gets its own | Fixed: `SET LOCAL statement_timeout = 0` after the table lock; `PoolAndStatementTimeoutIntegrationTest#rebuildIsNotCancelledByTheStatementLimit` (seen failing with 57014 first) |
| 4 | minor | `options` in `spring.liquibase.url` was not refused, and a Javadoc line said otherwise | Fixed: the guard checks both URLs; test extended |
| 5 | minor | Only the lock-timeout shape was tested at the flush | Fixed: `CommandDispatcherTest#optimisticConflictAtTheFlushIsAConcurrencyFailure` |

It confirmed D6 (no change to the command-log writer) and D10 (refuse `options` in the URL) as
sound, and the flush translation as sound and complete for the command path.

**Round 3 — MET, on condition of a green verify run** (by reading; it ran no build, because the
final verify run was in progress). All round-2 findings resolved; finding 2 (this document) was
left to this rewrite. It judged `SET LOCAL statement_timeout = 0` in the rebuild sound: it ends
with the rebuild's transaction on commit and on rollback, so the pooled connection gets its
session default back (the test checks every pool connection afterwards); the lock limit still
applies to the `LOCK TABLE` and to every later lock wait; the idle limit still applies. No
knowledge-base page still contradicts the behaviour.

| # | Severity | Finding | Resolution |
|---|---|---|---|
| 1 | minor | The runbook's list of start-up refusals named `options` in `DB_URL` only, not in `spring.liquibase.url` | Fixed in `infrastructure/observability.md` before the knowledge-base checks of the final run |

Its note, not a finding: a future caller that invokes `rebuild` inside a longer transaction would
carry the lifted statement limit to that transaction's end. Today the only caller is the actuator
endpoint, which opens none.

The condition is met: the final run is green and contains the three tests it named
(`PoolAndStatementTimeoutIntegrationTest#rebuildIsNotCancelledByTheStatementLimit`,
`CommandDispatcherTest#optimisticConflictAtTheFlushIsAConcurrencyFailure`,
`DatabaseTimeoutGuardTest#refusesOptionsInTheDatabaseUrl`).

## Automated Evidence

`evidence/last-run.json`, run at 2026-12-17 12:38 UTC, result `pass`, modules oms-core and
oms-knowledge-base. This is the run over the final code. Earlier runs: one at 11:45 UTC passed,
before the review's fixes; two others were stopped by hand before any result, to add a test and
to apply review findings.

| Module | Command | Exit | Log |
|---|---|---|---|
| — | policy check (changes since main) | PASS, 0 errors, 5 warnings | `last-run.json` |
| oms-core | `./gradlew check` (1021 s) | 0 | `evidence/oms-core-1.log` |
| oms-knowledge-base | `node ../tools/okf-check/okf-check.mjs .` | 0 | `evidence/oms-knowledge-base-1.log` |
| oms-knowledge-base | `npm --prefix ../tools/okf-check test` | 0 | `evidence/oms-knowledge-base-2.log` |
| oms-knowledge-base | `node ../tools/okf-check/check-kb-refs.mjs ..` | 0 | `evidence/oms-knowledge-base-3.log` |
| oms-knowledge-base | `node ../tools/docs-check/docs-check.mjs --root ..` | 0 | `evidence/oms-knowledge-base-4.log` |
| oms-knowledge-base | `npm --prefix ../tools/docs-check test` | 0 | `evidence/oms-knowledge-base-5.log` |

- oms-core test reports of that run: 1,260 unit and web-mvc tests in 158 classes
  (4 skipped: the load and profile runner tests, none of them named above), 537
  integration tests in 112 classes; no failure or error. Every class report carries a
  timestamp of this run.
- The classes this ticket added or changed, in that run: `DatabaseTimeoutGuardTest` 7 tests, `MigrationConnectionTest` 4, `CommandDispatcherTest` 27, `DatabaseTimeoutDefaultsIntegrationTest` 2, `LockTimeoutIntegrationTest` 7, `PoolAndStatementTimeoutIntegrationTest` 5, `QueryProfileIntegrationTest` 11; none failed, errored or skipped.
- The whole existing suite ran with the default limits (3 s, 30 s, 60 s, 5 s) and no test needed
  a change for them.
- Four of the five policy warnings are about `docker-compose.yml` and `oms-core/build.gradle`,
  which SPEC-0133 changed and this ticket did not. The fifth is this ticket's: the secret
  heuristic flags `MigrationConnection.java:38` (`String password = ownPassword.isBlank() ?
  pool.getPassword() : ownPassword;`). It is a false positive: the line passes on a configured
  value and holds no literal.

## Follow-ups

Notes are already on the tickets named; nothing here blocks the goal.

- **A 503 problem type** for "no connection" and "statement cancelled" on the command API, in
  place of 500. Needs a contract change; no ticket yet.
- **SPEC-0141**: `TaskOrchestrator` logs ERROR on every attempt for a lock timeout inside a task
  (note left there).
- **SPEC-0140**: no alert yet for lock timeouts, cancelled statements or pool timeouts; the
  signals are listed in the note left there.
- **SPEC-0138**: creates of one account behind a slow create now fail retryable after 3 s (note
  left there).
- **A limit for the whole transaction** (`transaction_timeout`) when PostgreSQL 17 is adopted.
- **Limits for sessions outside the pool**: the leader's connection and the archive replica's pool.
- **Relay idle margin**: make the guard account for dead-letter sends, or move them out of the
  drain's transaction.
- **Translate every failure of the dispatcher's flush**, not only concurrency failures (the
  alternative D11 rejected); revisit if another raw JPA exception shows up there.
- **An end-to-end test of a command and of a query request into a cancelled statement.**
- **TD-19** stays open: the rebuild's exclusive lock now makes fills fail and retry for its whole
  duration.
- **A child order behind a locked root** has no test of its own.

## Verdict

Verdict: GOAL MET
