# Tasks — SPEC-0136: Bound lock, statement and connection waits

> **Stage 3 of 3 — the executable plan.** The implement stage works top to bottom and ticks each
> box only when its `verify:` check passes. Keep tasks small (one focused change, about one
> red→green cycle) and in dependency order:
>
> 1. Contracts (oms-contracts) and regeneration
> 2. Migration (new Liquibase changelog)
> 3. Behaviour, one task per AC or slice: write the failing test, implement, make it green
> 4. Wiring: API, messaging, configuration
> 5. Observability (logs, metrics)
> 6. Knowledge base and docs
> 7. Full verification (`spec verify`)
>
> Format, which the gate parses:
>
> ```
> - [ ] **T-1** Imperative summary (AC-1, AC-2)
>   - files: path/one.java, path/two.yaml
>   - verify: `./gradlew test --tests 'org.example.oms…SomeTest'` passes
> ```
>
> Every AC must be covered by at least one task, and every task needs a `verify:` line. Tasks may
> be added during implementation; record why under Notes.

## Tasks

- [x] **T-1** Start-up guard: write failing `DatabaseTimeoutGuardTest` (idle limit not above the drain timeout is refused with both names and values; lock limit not below the statement limit is refused; defaults, a limit of 0 and `kafka.enabled=false` pass), then `DatabaseTimeoutGuard` (AC-8)
  - files: oms-core/src/main/java/org/example/oms/config/DatabaseTimeoutGuard.java, oms-core/src/test/java/org/example/oms/config/DatabaseTimeoutGuardTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.config.DatabaseTimeoutGuardTest'` passes
- [x] **T-2** Session limits and connection timeout: write failing `DatabaseTimeoutDefaultsIntegrationTest#pooledSessionsCarryTheDefaults`, then the `oms.database` values and the Hikari keys in `application.yml` (AC-1)
  - files: oms-core/src/main/resources/application.yml, oms-core/src/test/java/org/example/oms/integration/DatabaseTimeoutDefaultsIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.DatabaseTimeoutDefaultsIntegrationTest'` passes
- [x] **T-3** Lock timeout on the tree lock over Kafka and REST: new `LockTimeoutIntegrationTest` with its own context and short limits; `sessionsCarryTheConfiguredLimits`, `fillBehindAHeldLockIsRetriedAndAppliedOnce`, `restAnswers409RetryableWhileTheLockIsHeld` (AC-1, AC-2, AC-3)
  - files: oms-core/src/test/java/org/example/oms/integration/LockTimeoutIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.LockTimeoutIntegrationTest'` passes
- [x] **T-4** Lock timeout on the account limit row: add `createBehindALockedAccountLimit` (AC-4)
  - files: oms-core/src/test/java/org/example/oms/integration/LockTimeoutIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.LockTimeoutIntegrationTest'` passes
- [x] **T-5** Idle session ended: add `idleSessionIsEndedAndTheCommandBehindItApplies` (AC-6)
  - files: oms-core/src/test/java/org/example/oms/integration/LockTimeoutIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.LockTimeoutIntegrationTest'` passes
- [x] **T-6** Cancelled statement: new `PoolAndStatementTimeoutIntegrationTest` with its own context; `poolCarriesTheConfiguredLimits`, `statementOverTheLimitIsCancelled` (AC-1, AC-5)
  - files: oms-core/src/test/java/org/example/oms/integration/PoolAndStatementTimeoutIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.PoolAndStatementTimeoutIntegrationTest'` passes
- [x] **T-7** Guard refuses an `options` parameter in the database URL, which would replace the limits: `DatabaseTimeoutGuardTest#refusesOptionsInTheDatabaseUrl`, then the rule (AC-1). Replaces the dispatcher task of the first plan, which the revised design drops (D6)
  - files: oms-core/src/main/java/org/example/oms/config/DatabaseTimeoutGuard.java, oms-core/src/test/java/org/example/oms/config/DatabaseTimeoutGuardTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.config.DatabaseTimeoutGuardTest'` passes
- [x] **T-8** No connection fails fast and is retried, with no second wait for the pool: add `noConnectionFailsFastAndIsRetried` (AC-7)
  - files: oms-core/src/test/java/org/example/oms/integration/PoolAndStatementTimeoutIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.PoolAndStatementTimeoutIntegrationTest'` passes
- [x] **T-9** Migrations on their own connection: failing `MigrationConnectionTest` (URL with and without a query string) and `PoolAndStatementTimeoutIntegrationTest#migrationsHaveNoStatementLimit`, then `MigrationConnection` (AC-9)
  - files: oms-core/src/main/java/org/example/oms/config/MigrationConnection.java, oms-core/src/test/java/org/example/oms/config/MigrationConnectionTest.java, oms-core/src/test/java/org/example/oms/integration/PoolAndStatementTimeoutIntegrationTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.config.MigrationConnectionTest'` and `./gradlew integrationTest --tests 'org.example.oms.integration.PoolAndStatementTimeoutIntegrationTest'` pass
- [x] **T-10** Query service bounded and still read-only: add `QueryProfileIntegrationTest#sessionsAreReadOnlyAndBounded` (AC-10)
  - files: oms-core/src/test/java/org/example/oms/integration/QueryProfileIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.QueryProfileIntegrationTest'` passes
- [x] **T-11** Update the knowledge base: transaction pattern (bounded waits), exception handling (three failures), Kafka pattern (lock timeout), observability (what an operator sees and does), the environment variables where oms-core's are listed, and `log.md` (R-4 closed) (AC-1, AC-2, AC-8)
  - files: oms-knowledge-base/architecture/patterns/transaction-handling.md, oms-knowledge-base/framework/exception-handling.md, oms-knowledge-base/architecture/patterns/kafka-messaging.md, oms-knowledge-base/infrastructure/observability.md, oms-knowledge-base/log.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base`, `node tools/okf-check/check-kb-refs.mjs .` and `node tools/docs-check/docs-check.mjs --root .` report no errors
- [x] **T-12** Run spec verify (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-9, AC-10)
  - verify: `node specs/tools/spec.mjs verify SPEC-0136` exits 0
- [x] **T-13** A concurrency failure at the dispatcher's flush is thrown as one (review finding 1): failing `LockTimeoutIntegrationTest#fillDuringAProjectionRebuildIsRetriedNotDeadLettered` and `CommandDispatcherTest#lockTimeoutAtTheFlushIsAConcurrencyFailure`, `#otherFailureOfTheFlushKeepsItsType`, then the translating flush in `CommandDispatcher` (AC-2, AC-3)
  - files: oms-core/src/main/java/org/example/oms/service/command/CommandDispatcher.java, oms-core/src/test/java/org/example/oms/service/command/CommandDispatcherTest.java, oms-core/src/test/java/org/example/oms/integration/LockTimeoutIntegrationTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.command.CommandDispatcherTest'` and `./gradlew integrationTest --tests 'org.example.oms.integration.LockTimeoutIntegrationTest'` pass
- [x] **T-14** Migration connection keeps Liquibase's own URL and credentials when set (review finding 7): failing `MigrationConnectionTest#usesLiquibasesOwnUrlAndCredentialsWhenSet`, then the change (AC-9)
  - files: oms-core/src/main/java/org/example/oms/config/MigrationConnection.java, oms-core/src/test/java/org/example/oms/config/MigrationConnectionTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.config.MigrationConnectionTest'` passes
- [x] **T-15** Connection timeout of 0 is warned about; the no-connection test asserts the cause and holds the whole pool (review findings 5 and 8) (AC-1, AC-7)
  - files: oms-core/src/main/java/org/example/oms/config/DatabaseTimeoutGuard.java, oms-core/src/test/java/org/example/oms/config/DatabaseTimeoutGuardTest.java, oms-core/src/test/java/org/example/oms/integration/PoolAndStatementTimeoutIntegrationTest.java, oms-core/src/main/resources/application.yml
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.config.DatabaseTimeoutGuardTest'` and `./gradlew integrationTest --tests 'org.example.oms.integration.PoolAndStatementTimeoutIntegrationTest'` pass
- [x] **T-16** Knowledge base after the review (findings 1 to 4, 6): command log (no row without a connection), command API (409 after a lock timeout, 500 after a pool timeout), TD-19, transaction pattern (the flush, Liquibase's own settings, the relay's margin), observability, README (AC-2, AC-7)
  - files: oms-knowledge-base/domain/model/command-log.md, oms-knowledge-base/domain/interfaces/command-api.md, oms-knowledge-base/architecture/technical-debt/technical-debt-register.md, oms-knowledge-base/architecture/patterns/transaction-handling.md, oms-knowledge-base/infrastructure/observability.md, oms-core/README.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base`, `node tools/okf-check/check-kb-refs.mjs .` and `node tools/docs-check/docs-check.mjs --root .` report no errors
- [x] **T-17** The projection rebuild lifts the statement limit for its transaction (review round 2, design D12): failing `PoolAndStatementTimeoutIntegrationTest#rebuildIsNotCancelledByTheStatementLimit`, then `SET LOCAL statement_timeout = 0` in `ProjectionRebuilder.rebuild` (AC-5)
  - files: oms-core/src/main/java/org/example/oms/projection/ProjectionRebuilder.java, oms-core/src/test/java/org/example/oms/integration/PoolAndStatementTimeoutIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.PoolAndStatementTimeoutIntegrationTest'` passes
- [x] **T-18** Guard refuses `options` in `spring.liquibase.url` too; an optimistic conflict at the dispatcher's flush is pinned by a test (review round 2, findings 4 and 5) (AC-1, AC-2)
  - files: oms-core/src/main/java/org/example/oms/config/DatabaseTimeoutGuard.java, oms-core/src/main/java/org/example/oms/config/MigrationConnection.java, oms-core/src/test/java/org/example/oms/config/DatabaseTimeoutGuardTest.java, oms-core/src/test/java/org/example/oms/service/command/CommandDispatcherTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.config.DatabaseTimeoutGuardTest' --tests 'org.example.oms.service.command.CommandDispatcherTest'` passes
- [x] **T-19** Knowledge base after review round 2: the projections page (fills fail and retry during a rebuild, the rebuild's limits), TD-19, transaction pattern and runbook brought in line with D12 (AC-2, AC-5)
  - files: oms-knowledge-base/architecture/concepts/projections.md, oms-knowledge-base/architecture/technical-debt/technical-debt-register.md, oms-knowledge-base/architecture/patterns/transaction-handling.md, oms-knowledge-base/infrastructure/observability.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base`, `node tools/okf-check/check-kb-refs.mjs .` and `node tools/docs-check/docs-check.mjs --root .` report no errors
- [x] **T-20** Run spec verify again (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-9, AC-10)
  - verify: `node specs/tools/spec.mjs verify SPEC-0136` exits 0

## Notes

- T-3 to T-6 and T-8 add tests for behaviour that T-2's configuration switches on; the code they
  exercise (the concurrency back-off, the REST advice) exists. Each is seen failing first by
  running it once with the limit it depends on set to 0 (off) in its context, where that is
  cheap; otherwise the reason it would fail without T-2 is stated in the test's Javadoc.
- T-1 comes before T-2 so that the configuration is never without its check.
- T-7 (revised 2026-12-17, design reopened): its rule and test were written together with T-2, when
  the driver's precedence was read in its source, so this test was not seen failing on its own.
- T-13 to T-20 (added 2026-12-17) resolve the independent review's findings of two rounds; the design was
  reopened for them.
- The full `check` in T-12 is what shows whether an existing test or job waits longer than a
  default limit.
