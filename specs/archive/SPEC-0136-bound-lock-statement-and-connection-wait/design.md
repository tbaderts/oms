# Design — SPEC-0136: Bound lock, statement and connection waits

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

How oms-core waits on the database today:

- **Configuration.** `oms-core/src/main/resources/application.yml` sets only the pool size
  (`spring.datasource.hikari.minimum-idle: 8`, `maximum-pool-size: 32`). No session limit, and
  Hikari's `connection-timeout` is its default of 30 s. `application-query.yml` (profile `query`)
  sets `hikari.read-only` and a `connection-init-sql` that makes every session read-only.
- **Row locks of commands.** Both are JPA queries with `@Lock(PESSIMISTIC_WRITE)`, so Hibernate
  runs them:
  - `OrderRepository.findLockedByOrderId`, called by `service/tree/TreeLock.lock` (root first, then
    the member). Fills call it from `ExecutionCommandProcessor.lockOrder`, before the pipeline;
    lifecycle commands from `LoadOrderTask`, inside it.
  - `AccountLimitRepository.findLockedByAccount`, called by
    `PreTradeLimitService` from `ValidateOrderTask` of a create.
- **What a lock timeout becomes.** PostgreSQL answers SQLSTATE `55P03`. Hibernate 7.4's
  `PostgreSQLDialect` turns it into `LockTimeoutException`, JPA into
  `jakarta.persistence.LockTimeoutException`, and Spring into `CannotAcquireLockException`, a
  `ConcurrencyFailureException`. (Read in the sources of hibernate-core 7.4.1 and spring-orm.)
  - `PipelineResults.rethrowConcurrencyFailure` throws a task's concurrency failure as itself.
  - Kafka: `config/CommandBackOffs.isConcurrencyFailure` gives it the unbounded concurrency
    back-off in `KafkaConsumerConfig.commandErrorHandler`.
  - REST: `api/GlobalExceptionHandler.handleOptimisticLocking` answers 409
    `urn:oms:error:concurrent-modification`, `retryable: true`.
  - None of this runs today, because no timeout is set.
  - **One path does not get there** (found by the independent review on 2026-12-17 and reproduced
    by `LockTimeoutIntegrationTest#fillDuringAProjectionRebuildIsRetriedNotDeadLettered`).
    `CommandDispatcher.dispatchBound` ends an applied command with `entityManager.flush()`, on
    the injected `EntityManager`, where nothing translates exceptions. A lock wait that only
    shows when deferred inserts are written surfaces there as a raw
    `jakarta.persistence.PessimisticLockException`: a fill's projection row while
    `ProjectionRebuilder` holds the projection table in EXCLUSIVE mode. Neither
    `CommandBackOffs` nor the REST advice knows that type, so REST answered 500 and Kafka would
    dead-letter the fill after the retry window. Before this ticket such a fill waited.
- **A cancelled statement** is SQLSTATE `57014`: Hibernate's `QueryTimeoutException`, Spring's
  `QueryTimeoutException`. `ErrorClassifier` (oms-kafka-errors) treats it as retryable; REST
  answers 500 through the catch-all handler.
- **The pool.** A transaction that cannot get a connection fails with
  `CannotCreateTransactionException`, caused by Hikari's `SQLTransientConnectionException`.
  `CommandDispatcher.dispatch` is `@Transactional` and Hibernate takes the connection when the
  transaction begins, so the failure is thrown before `dispatch` runs: `dispatchBound` never sees
  it, no `FAILED` row is attempted and nothing waits for the pool a second time. (Corrected
  2026-12-17 during implementation; the first version of this design assumed the opposite. Shown by
  `PoolAndStatementTimeoutIntegrationTest#noConnectionFailsFastAndIsRetried`: the command's only
  row is `APPLIED` and `oms.command_log.write_failures` does not move.)
- **The outbox relay** (`service/OutboxRelay.drainBatch`) sends its batch inside the claiming
  transaction and awaits the broker for up to `kafka.outbox.drain-timeout-ms` (30 s). Its session
  is idle in a transaction for that long.
- **Migrations.** Spring Boot's `LiquibaseAutoConfiguration` runs the changelog on the main
  `DataSource`, unless a `LiquibaseConnectionDetails` with a URL is present; then it opens a
  connection of its own (`SimpleDriverDataSource`).
- **Jobs on the pool**: `archive/PartitionMaintenance` (DDL; sets its own `lock_timeout` with
  `SET LOCAL`), `archive/RetentionJob` (deletes per order), `reconciliation/EventLogReconciler`
  (pages), `projection/ProjectionRebuilder` (`LOCK TABLE … IN EXCLUSIVE MODE`, then per-order
  work), `archive/ReplicationHeartbeat` (one row). (Corrected 2026-12-17: the first version said
  none of them scans without a limit. `ProjectionRebuilder.rebuild` reads whole tables:
  `orderEventRepository.findAll`, `executionRepository.findAll` and the projection's own
  `findAll`. See D12: the rebuild lifts the statement limit for its transaction.)
- **Not on the pool**: `service/leadership/Leadership` (its own connection) and
  `archive/ReplicaDatabase` (its own pool to the replica).

Closest existing examples: `config/SecurityPropertiesGuard` and `QueryProfileGuard` for a start-up
check; `CommandRetryBudgetIntegrationTest` for a test of the concurrency back-off;
`PreTradeLimitConcurrencyIntegrationTest` for the account limit row.

Read: `architecture/patterns/transaction-handling.md`, `architecture/patterns/kafka-messaging.md`,
`framework/exception-handling.md`, the review's R-4.

## Approach

Four changes, all in oms-core: configuration, a start-up check, the migrations' connection and
(added 2026-12-17 after the review) the translation of a concurrency failure at the dispatcher's
flush.
(The first version had a fourth, skipping the command-log row when no connection could be had; it
was dropped on 2026-12-17, see Context and D6.)

**1. Session limits and connection timeout (configuration).** `application.yml` gains:

```yaml
oms:
  database:
    # Bounds on every wait of a pooled session (SPEC-0136), in milliseconds; 0 switches one off.
    lock-timeout-ms: ${DB_LOCK_TIMEOUT_MS:3000}
    statement-timeout-ms: ${DB_STATEMENT_TIMEOUT_MS:30000}
    idle-in-transaction-timeout-ms: ${DB_IDLE_IN_TRANSACTION_TIMEOUT_MS:60000}
    connection-timeout-ms: ${DB_CONNECTION_TIMEOUT_MS:5000}
spring:
  datasource:
    hikari:
      connection-timeout: ${oms.database.connection-timeout-ms}
      data-source-properties:
        # Sent in the connection's start-up packet: session defaults, so RESET and SET LOCAL work.
        options: >-
          -c lock_timeout=${oms.database.lock-timeout-ms}
          -c statement_timeout=${oms.database.statement-timeout-ms}
          -c idle_in_transaction_session_timeout=${oms.database.idle-in-transaction-timeout-ms}
```

Hikari hands `data-source-properties` to the driver; pgjdbc sends `options` when it connects. The
`query` profile inherits these keys and keeps its own `connection-init-sql`, so its sessions are
read-only and bounded (AC-10).

**2. Start-up check.** New `config/DatabaseTimeoutGuard` (`InitializingBean`, like
`SecurityPropertiesGuard`), reading the four values, `kafka.enabled` and
`kafka.outbox.drain-timeout-ms`:

- refuses to start when the relay runs (`kafka.enabled=true`), the idle limit is not 0 and it is
  not greater than the drain timeout. Message: both property names, both values, and the
  environment variables (AC-8);
- refuses to start when lock and statement limit are both set and the lock limit is not the
  smaller one. Otherwise a lock wait would end as a cancelled statement, which is not a
  concurrency failure and would use up the dead-letter budget;
- refuses to start when `spring.datasource.url`, or `spring.liquibase.url` when that is set,
  carries an `options` parameter (added 2026-12-17).
  pgjdbc takes a URL parameter before the property of the same name
  (`org.postgresql.Driver.parseURL`, 42.7.11), so the limits of change 1 would silently not apply;
- refuses a limit that is missing or negative;
- logs one INFO line with the four values, and one WARN line per limit that is 0 (off). That
  includes the connection timeout: Hikari reads 0 as "wait without end".

**3. Migrations on their own connection.** New `config/MigrationConnection`, a
`@Configuration` with one bean of type `LiquibaseConnectionDetails`, present when
`spring.liquibase.enabled` is not false. It takes URL, user and password from Spring Boot's
`JdbcConnectionDetails` and appends to the URL
`options=-c lock_timeout=<lock> -c statement_timeout=0 -c idle_in_transaction_session_timeout=0`
(URL-encoded; `?` or `&` as the URL needs). Boot then runs the changelog on a
`SimpleDriverDataSource` with that URL: migrations keep the lock limit and have no statement
limit (AC-9). The bean replaces Boot's own, which reads `spring.liquibase.url`, `user` and
`password`; so that a deployment with a migration role of its own does not lose them without a
sign, the bean uses each of the three when it is set and the pool's value otherwise (added
2026-12-17).

**4. Nothing in the dispatcher or the command log.** A command that gets no connection fails
before its transaction begins, after one connection timeout (AC-7). It leaves no command-log row,
because there is no connection to write one with; the Kafka retry listener and the REST advice log
it, and `oms.commands.consumed{outcome="failed"}` counts it.

**5. Nothing in the classification.** `CommandBackOffs`, `PipelineResults` and the REST advice
already treat `CannotAcquireLockException` as intended. The tests of AC-2 to AC-4 are what this
ticket adds there.

**6. A concurrency failure at the dispatcher's flush is thrown as one** (added 2026-12-17).
`CommandDispatcher` flushes through a private method that catches a `RuntimeException` of the
flush, translates it with the JPA dialect (`HibernateJpaDialect.translateExceptionIfPossible`,
what Spring applies to every repository call) and, when the translation is a
`ConcurrencyFailureException`, throws that; any other failure is rethrown as it is. The existing
`catch` then logs the `FAILED` row and rethrows, so the entry points see a lock timeout, a
deadlock or an optimistic conflict from the flush exactly as they see one from a repository.

```mermaid
sequenceDiagram
    participant K as Kafka listener
    participant P as Processor (transaction)
    participant DB as PostgreSQL
    participant O as Other session
    O->>DB: holds the order's row lock
    K->>P: fill
    P->>DB: SELECT … FOR UPDATE (TreeLock)
    DB-->>P: 55P03 after lock_timeout
    P-->>K: CannotAcquireLockException (command log: FAILED)
    Note over K: concurrency back-off, no retry budget
    O->>DB: COMMIT
    K->>P: fill (redelivered)
    P->>DB: lock, apply, commit
```

Where each What-Changes bullet of the proposal happens:

| Proposal bullet | Where |
|---|---|
| Three session limits, connection timeout | `application.yml` (1) |
| Lock timeout is a concurrency failure, Kafka and REST | existing code; tests (5); the dispatcher's flush (6) |
| Cancelled statement is transient | existing code; test |
| Idle session ended | PostgreSQL, by (1); test |
| No connection fails after 5 s | (1); no code change (4) |
| Refuses to start below the drain timeout | `DatabaseTimeoutGuard` (2) |
| Migrations without statement limit | `MigrationConnection` (3) |
| Query service bounded | inherits (1); test |

## Contract Changes

None — no OpenAPI path, schema or Avro field changes. The 409 and 500 answers are the existing
ones.

## Data & Persistence

None — session settings only. No entity, no changeset. The settings are per connection of
oms-core's pool; nothing is set on the database or the role.

## Events & Messaging

None — no event, outbox message or topic changes. A command that meets a lock timeout is
redelivered on the existing path; ordering per key is kept because the listener retries the same
record before the next.

## Domain, State & Orchestration

No transition, pipeline step or validation rule changes. Error answers, all existing:

| Failure | Kafka | REST |
|---|---|---|
| Lock timeout (`CannotAcquireLockException`) | retried with the concurrency back-off, never dead-lettered | 409 `urn:oms:error:concurrent-modification`, `retryable: true` |
| Cancelled statement (`QueryTimeoutException`) | retried for the error policy's window, then dead-lettered | 500 `urn:oms:error:internal` |
| No connection (`CannotCreateTransactionException`) | as a cancelled statement | 500 `urn:oms:error:internal` |
| Session ended while idle in a transaction | the stuck command fails on its next statement and is retried as above | 500 for the stuck request |

## Alternatives & Decisions

- **D1 — The limits are set in the connection's start-up options**
  (`hikari.data-source-properties.options`). Alternatives:
  - *`connection-init-sql`*: one string per pool, and the `query` profile already uses it; the
    profile would have to repeat the limits.
  - *`ALTER ROLE … SET` or `ALTER DATABASE … SET` in a changeset*: binds every session of the
    role, operators and migrations included, and the limits would no longer be configuration.
  - *Parameters on `DB_URL`*: the URL belongs to the deployment.
  - *A JPA lock-timeout hint on the two queries*: bounds only those two statements, not a wait on
    a unique index or a table lock.
- **D2 — Four millisecond values under `oms.database`, one environment variable each.**
  Milliseconds, because they are interpolated into the options string and into Hikari's own
  millisecond setting. Operators set `DB_*_MS`; the Hikari keys are not meant to be set directly,
  and the guard reads the `oms.database` values.
- **D3 — The guard checks properties, not the live session.** It follows the two existing guards
  and can be tested without a database. AC-1's test reads the live sessions, so the path from
  property to session is proven once.
- **D4 — 0 switches a limit off and is allowed**, with a WARN line. An operator may need to lift a
  limit during an incident; refusing to start would take that away.
- **D5 — Migrations get a connection of their own through `LiquibaseConnectionDetails`.**
  Alternatives:
  - *`SET statement_timeout = 0` on the pooled connection*: the setting would stay on the
    connection when it returns to the pool.
  - *`spring.liquibase.url` in YAML*: no place for the lock limit, which migrations keep (a DDL
    statement waiting for a table lock blocks every later reader of that table).
  - *A second `DataSource` bean with `@LiquibaseDataSource`*: makes Boot's `DataSource`
    auto-configuration back off (the reason `ReplicaDatabase` is not a bean).
  - An `options` parameter in `DB_URL` cannot occur here: the guard refuses it (change 2).
- **D6 — No change to `CommandDispatcher` or `CommandLogWriter`** (revised 2026-12-17). The first
  version skipped the `FAILED` row when no connection could be had, to avoid a second wait for
  the pool. There is no second wait: the failure happens before the dispatcher runs (Context).
  What remains is a command that fails for another reason while the pool is empty: its `FAILED`
  row waits one connection timeout and is then counted on `oms.command_log.write_failures`, as
  before, only bounded at 5 s where it was 30 s.
- **D10 — An `options` parameter in the database URL is refused, not merged** (added
  2026-12-17). Alternatives: *merge it into the options string* (parsing a deployment's URL, for a
  case no deployment has); *document it* (the limits would be lost without a sign, which is what
  the ticket's goal rules out).
- **D7 — No new exception mapping.** The lock timeout reaches the existing concurrency path
  through Hibernate. Spring's own JDBC translator has no entry for `55P03` (class 55), so a lock
  timeout through `JdbcTemplate` would be an `UncategorizedSQLException`. Only jobs use
  `JdbcTemplate`, not commands; a job that meets one fails its run and comes again on its
  schedule. The pattern page says that a command takes its locks through JPA.
- **D11 — Only a concurrency failure of the flush is translated** (added 2026-12-17).
  Alternatives:
  - *Translate every failure of the flush*, as a repository would: also turns a constraint
    violation at the flush from a 500 into the advice's 409 for integrity violations and changes
    how Kafka classifies it. That may be right, but it is not about waits and no test asks for it.
  - *Teach `CommandBackOffs` and the REST advice the JPA lock exceptions*: two places to keep in
    step, and every future entry point a third.
  - *Flush through a repository*: `saveAndFlush` needs an entity; a repository method added only
    to flush hides what the dispatcher does.
  - The dialect is a stateless `HibernateJpaDialect` held by the dispatcher: the same translation
    the application's repositories get, without a new constructor argument in five tests.
- **D12 — The projection rebuild lifts the statement limit for its own transaction** (revised
  2026-12-17 after the second review round; the first version left the rebuild under the limit).
  `ProjectionRebuilder.rebuild` runs `SET LOCAL statement_timeout = 0` after it has its table
  lock. The proposal resolved that a job which needs longer gets its own limit, and the rebuild
  does: it reads whole tables. It keeps the lock limit, so a rebuild that cannot lock its table
  within 3 s fails and is run again, and the idle limit, which it does not come near (it sends
  statements throughout). `SET LOCAL` ends with the transaction, so the pooled connection has its
  limit back afterwards. That the rebuild loads everything in one transaction stays TD-19.
- **D8 — `TaskOrchestrator`'s log level is not changed.** A lock timeout inside a task
  (`LoadOrderTask`, `ValidateOrderTask`) is logged at ERROR by the orchestrator on every attempt,
  as any task exception is since SPEC-0134, while the Kafka retry listener logs WARN until the
  120th attempt. Lowering it for concurrency failures belongs with SPEC-0141 (one fact line per
  command).
- **D9 — No dependency and no build change** (P-17).

## Risks & Mitigations

- **A test or a job that legitimately waits longer than a limit.** The defaults apply to every
  integration test. The full `check` shows any; a job that needs longer sets its own limit with
  `SET LOCAL`, as `PartitionMaintenance` does.
- **Creates for one account behind a slow price service.** A create holds the account's limit row
  until it commits, and fetches the reference price inside that transaction (up to about 4 s).
  With a slow price service, the creates queued behind it now fail after 3 s with 409 `retryable`
  (REST) or are retried (Kafka), where they waited. SPEC-0138 moves the price call out.
- **Fills during a projection rebuild** fail with a lock timeout and are retried until the
  rebuild's table lock is gone. They waited before; the Kafka path never dead-letters them. This
  holds only with change 6: the lock wait shows at the dispatcher's flush.
- **The relay's session can be idle for longer than the drain timeout.** After the drain,
  `OutboxRelay` dead-letters each failed row with a synchronous send of up to 10 s
  (`OutboxDeadLetterPublisher`) before its next statement. With the defaults the guard leaves 30 s
  for that; three failed rows whose dead-letter sends all run into their timeout pass it. The
  session is then ended, the batch rolls back and is published again (delivery is at least once,
  consumers de-duplicate). Not guarded: it needs several poison rows and a broker that is nearly
  down. The guard's rule is a floor, and the default keeps a margin above it.
- **A projection rebuild has no statement limit** (D12): it runs as long as it did before this
  ticket, holding its table lock, while fills fail and retry behind it.
- **ERROR lines while a lock is held** (D8): one per attempt of a lifecycle command or create.
- **The relay's session ended in mid-drain** if someone sets the idle limit below the drain
  timeout: the guard refuses that configuration.
- **A stuck command whose session PostgreSQL ended** finds a dead connection on its next
  statement. Hikari discards it; the command fails as transient and is retried.
- **Pool exhaustion lasting longer than the retry window** dead-letters the commands that arrive
  meanwhile, as before; they only fail faster. The dead letters can be redriven.
- **Flaky timing tests.** The tests use short limits (hundreds of milliseconds) and assert upper
  bounds with a two-second margin; "held longer than" is driven by the test, not by sleeping to a
  guess.

## Test Strategy

Two new integration classes, each with its own context (`isolate(…)`) and short limits set through
the environment variable names, which also proves the names:

- `LockTimeoutIntegrationTest`: lock 500 ms, idle 4 s, drain timeout 2 s; retry window 3 s as in
  every integration context.
- `PoolAndStatementTimeoutIntegrationTest`: statement 1 s, lock 500 ms (the guard wants it below
  the statement limit), connection timeout 500 ms, pool of 6. The retry window is 3 s as in every
  integration context (the base class sets it and a subclass cannot override it), so the test
  returns the connections as soon as the fill's first attempt has failed.

The lock holder is a plain JDBC connection to the test database, outside the pool.

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration | `DatabaseTimeoutDefaultsIntegrationTest#pooledSessionsCarryTheDefaults` (new, shared default context); `LockTimeoutIntegrationTest#sessionsCarryTheConfiguredLimits`; `PoolAndStatementTimeoutIntegrationTest#poolCarriesTheConfiguredLimits` | `SHOW` on a pooled connection answers `3s`, `30s`, `1min` and `HikariDataSource.getConnectionTimeout()` is 5000; in the two other contexts the values set by `DB_LOCK_TIMEOUT_MS`, `DB_IDLE_IN_TRANSACTION_TIMEOUT_MS`, `DB_STATEMENT_TIMEOUT_MS`, `DB_CONNECTION_TIMEOUT_MS` |
| AC-2 | integration | `LockTimeoutIntegrationTest#fillBehindAHeldLockIsRetriedAndAppliedOnce` | Outside session locks the order's row; fill sent on the command topic; the lock is held until the retry window has passed and at least two `FAILED` rows exist; then: no `REFUSED` row, no execution, no dead letter; after release one execution, one `APPLIED` row, still no dead letter |
| AC-3 | integration | `LockTimeoutIntegrationTest#restAnswers409RetryableWhileTheLockIsHeld` | Fill and `OrderCancelRequestCmd` over the command API while the row is locked: 409, `$.type` `urn:oms:error:concurrent-modification`, `$.retryable` true, each in less than lock timeout + 2 s; no execution, cancel state unchanged; after release both answer 2xx |
| AC-4 | integration | `LockTimeoutIntegrationTest#createBehindALockedAccountLimit` | Outside session locks the account's `account_limit` row; create over REST: 409 `retryable` within the bound, no order for the `clOrdId`; the same create on the command topic: `FAILED` rows, no dead letter; after release exactly one order with that `clOrdId` |
| AC-5 | integration | `PoolAndStatementTimeoutIntegrationTest#statementOverTheLimitIsCancelled` | `select pg_sleep(5)` through `JdbcTemplate` throws Spring's `QueryTimeoutException` with SQLSTATE `57014` at the limit; through the `EntityManager` in a transaction it throws a `PersistenceException` caused by Hibernate's `QueryTimeoutException` (Hibernate does not use the JPA type once the transaction is aborted), which the JPA dialect translates to Spring's `QueryTimeoutException` as it does for repositories; the next statement on the pool succeeds; `ErrorClassifier.isRetryable` is true for each |
| AC-6 | integration | `LockTimeoutIntegrationTest#idleSessionIsEndedAndTheCommandBehindItApplies` | A connection borrowed from the pool locks the order's row and runs nothing; a fill is sent on the command topic; it is applied exactly once, not before the idle limit has passed; the borrowed connection is no longer valid |
| AC-7 | integration | `PoolAndStatementTimeoutIntegrationTest#noConnectionFailsFastAndIsRetried` | The test borrows connections until the pool gives none; a fill over REST is answered 5xx in less than connection timeout + 2 s; a fill on the command topic is counted `failed`, then the connections are returned and it is applied exactly once, no dead letter; its only command-log row is `APPLIED` and `oms.command_log.write_failures` is unchanged |
| AC-8 | unit, integration | `LockTimeoutIntegrationTest#startUpFailsWhenTheIdleLimitIsNotAboveTheDrainTimeout` (a second instance started with idle 1500 ms and drain 2000 ms fails to start; the root cause names both settings and values); `DatabaseTimeoutGuardTest#refusesAnIdleLimitNotAboveTheDrainTimeout`, `#startsWithTheDefaults`, `#refusesALockLimitNotBelowTheStatementLimit`, `#idleLimitIsNotCheckedWithoutTheRelay`, `#aLimitOfZeroIsAllowed`, `#refusesOptionsInTheDatabaseUrl`, `#aNegativeLimitIsRefused` | `IllegalStateException` whose message has `oms.database.idle-in-transaction-timeout-ms`, `kafka.outbox.drain-timeout-ms` and both values; no exception with the defaults, with `kafka.enabled=false`, or with a limit of 0 |
| AC-9 | integration | `PoolAndStatementTimeoutIntegrationTest#migrationsHaveNoStatementLimit`; `MigrationConnectionTest` (unit: URL with and without a query string) | On the `SpringLiquibase` bean's `DataSource`, with a pool statement limit of 1 s: `select pg_sleep(1.5)` completes, `SHOW statement_timeout` is `0`, `SHOW lock_timeout` is the configured lock limit |
| AC-10 | integration | `QueryProfileIntegrationTest#sessionsAreReadOnlyAndBounded` (existing class, new method) | A `QueryInstance` started with `DB_STATEMENT_TIMEOUT_MS` and `DB_CONNECTION_TIMEOUT_MS`: `SHOW statement_timeout` on its pool answers that value, its Hikari connection timeout is the one set, and an `INSERT` on it fails with SQLSTATE `25006` |

Added 2026-12-17 for change 6 and the review's other findings:

- `LockTimeoutIntegrationTest#fillDuringAProjectionRebuildIsRetriedNotDeadLettered`: an outside
  session holds `LOCK TABLE order_execution_projection IN EXCLUSIVE MODE`; a fill over REST is
  answered 409 retryable; a fill on the command topic has `FAILED` rows for longer than the retry
  window, no dead letter, and is applied once after the lock is gone.
- `CommandDispatcherTest#lockTimeoutAtTheFlushIsAConcurrencyFailure` and
  `#otherFailureOfTheFlushKeepsItsType`.
- `MigrationConnectionTest#usesLiquibasesOwnUrlAndCredentialsWhenSet`;
  `DatabaseTimeoutGuardTest#refusesOptionsInTheDatabaseUrl` also covers `spring.liquibase.url`.
- `PoolAndStatementTimeoutIntegrationTest#rebuildIsNotCancelledByTheStatementLimit` (D12): a
  `ProjectionRebuilder` built with a projection whose `retainOnly` runs `select pg_sleep(1.5)`
  completes under a pool statement limit of 1 s, and the pool's sessions answer `1s` afterwards.
- `CommandDispatcherTest#optimisticConflictAtTheFlushIsAConcurrencyFailure`.
- `DatabaseTimeoutGuardTest#aLimitOfZeroIsAllowed` also covers a connection timeout of 0.
- `PoolAndStatementTimeoutIntegrationTest#noConnectionFailsFastAndIsRetried` asserts the cause of
  the 5xx (`CannotCreateTransactionException` from Hikari's timeout) and takes connections until
  it holds the whole pool.

Also: `DatabaseTimeoutDefaultsIntegrationTest#theLimitsSurviveAReset` (the limits are session
defaults: `RESET ALL` keeps them), and the whole oms-core `check` for the effect of the defaults
on the existing suite.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract touched |
| P-02 | Specification before code, generated models only | n/a | No API or schema change; the answers are existing ones |
| P-03 | Never edit generated code | comply | Nothing under `build/generated` is touched |
| P-04 | Contracts evolve compatibly | n/a | No contract touched |
| P-05 | Every state change is recorded in the event log | comply | No state change is added; a command that times out rolls back whole |
| P-06 | Kafka only through the transactional outbox | comply | No publishing code; the relay is only protected by the start-up check |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change; the limits are session settings, not `ALTER ROLE` (D1) |
| P-08 | Concurrency and idempotency are explicit | comply | A lock wait now ends as a concurrency failure and is retried; "applied exactly once" is asserted after every retry (AC-2, AC-4, AC-6, AC-7) |
| P-09 | Commands and queries stay separate | comply | Configuration shared by both pools; no command code in the query path |
| P-10 | State transitions go through the state machine and task pipeline | comply | No transition or step added |
| P-11 | Layering and conventions | comply | Guard and migration connection in `org.example.oms.config`, beside the existing guards |
| P-12 | Jackson 3 only | n/a | No JSON code |
| P-13 | Errors and validation follow the framework specs | comply | Existing 409 and 500 problems; `framework/exception-handling.md` gains the three failures |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Table above; each test is written and seen failing before its change |
| P-15 | Observability | comply | One INFO line with the limits at start-up, WARN for a limit that is off; lock timeouts show as `FAILED` rows, `oms.commands.consumed{outcome="failed"}` and the retry listener's lines; pool waits as `hikaricp_connections_timeout_total` |
| P-16 | Security | comply | No secret in the options string or the log line (URL and password are not logged); migrations use the same credentials as today |
| P-17 | Simplicity and dependencies | comply | No dependency, no build change; two small classes and YAML (D9); a planned dispatcher change dropped as unnecessary (D6) |
| P-18 | Modules build standalone | comply | oms-core only; `./gradlew check` there |
| P-19 | Documentation follows behaviour | comply | Pages below |

## Knowledge Base Updates

- `architecture/patterns/transaction-handling.md`: a section on bounded waits: the four limits,
  their defaults and variables, what each failure becomes, that a command takes its locks through
  JPA (D7), that migrations run on their own connection, and the relay constraint.
- `framework/exception-handling.md`: the Kafka and REST tables get lock timeout, cancelled
  statement and no connection.
- `architecture/patterns/kafka-messaging.md`: rule 5's concurrency failure names the lock timeout
  as a case that now occurs.
- `infrastructure/observability.md`: what an operator sees and does for lock timeouts and pool
  timeouts (lines, counters, `pg_locks`, lifting a limit).
- `infrastructure/local-docker-stack.md`: the four environment variables, if it lists oms-core's.
- `oms-core/README.md`: the four environment variables, if it lists configuration.
- `log.md`: entry; R-4 of the architecture review closed.
- Added 2026-12-17 after the review: `domain/model/command-log.md` (a command without a
  connection leaves no row), `domain/interfaces/command-api.md` (409 after a lock timeout, 500
  after a pool timeout or a cancelled statement), `architecture/technical-debt/technical-debt-register.md`
  (TD-19: fills fail and retry during a rebuild), `architecture/concepts/projections.md` (the
  rebuild's locking and limits).
