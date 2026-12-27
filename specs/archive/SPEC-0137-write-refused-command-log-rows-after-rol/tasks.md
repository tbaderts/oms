# Tasks — SPEC-0137: Write refused command log rows after rollback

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

- [x] **T-1** One-connection tests first: new `CommandLogOneConnectionIntegrationTest` (pool of 1, own world, spy on `CommandLogWriter`) with `refusedRestCommandIsLoggedOnOneConnection`, `refusedKafkaCommandIsLoggedOnOneConnection`, `failedRestCommandIsLoggedOnOneConnection` and `orderIsUnlockedWhenTheRowIsWritten`; run it against today's dispatcher and record that it fails (AC-1, AC-2, AC-3)
  - files: oms-core/src/test/java/org/example/oms/integration/CommandLogOneConnectionIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.CommandLogOneConnectionIntegrationTest'` fails on the current dispatcher (second connection: write failure or no transaction-free write), failures recorded in Notes
- [x] **T-2** Dispatcher unit tests first: adapt `CommandDispatcherTest` to a `PlatformTransactionManager` mock and add `refusedRowIsWrittenAfterTheTransactionEnded`, `failedRowIsWrittenAfterTheTransactionEnded`, `noRowWhenTheTransactionCannotBegin`, `commitFailureOfAnAppliedCommandLeavesNoRow`, `rollbackFailureStillLogsTheFailure`, `refusalAfterAGlobalRollbackOnlyRollsBackQuietly` (AC-3, AC-5, AC-6)
  - files: oms-core/src/test/java/org/example/oms/service/command/CommandDispatcherTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.command.CommandDispatcherTest'` compiles and the new tests fail before T-3
- [x] **T-3** `CommandDispatcher` runs the command in a `TransactionTemplate` and writes `REFUSED`/`FAILED` after it ended (design Approach, D1–D5); `CommandLogWriter` Javadoc (AC-1, AC-2, AC-3, AC-5, AC-6)
  - files: oms-core/src/main/java/org/example/oms/service/command/CommandDispatcher.java, oms-core/src/main/java/org/example/oms/service/commandlog/CommandLogWriter.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.command.CommandDispatcherTest'` and `./gradlew integrationTest --tests 'org.example.oms.integration.CommandLogOneConnectionIntegrationTest'` pass
- [x] **T-4** No connection: tighten `PoolAndStatementTimeoutIntegrationTest#noConnectionFailsFastAndIsRetried` to connection timeout + 1 s (AC-5)
  - files: oms-core/src/test/java/org/example/oms/integration/PoolAndStatementTimeoutIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.PoolAndStatementTimeoutIntegrationTest'` passes
- [x] **T-5** Existing command-log, Kafka and lock tests still hold under the new dispatcher (AC-4, AC-6)
  - files: none (tests run as they are)
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.CommandLogIntegrationTest' --tests 'org.example.oms.integration.CommandLogKafkaIntegrationTest' --tests 'org.example.oms.integration.VenueFactRefusalIntegrationTest' --tests 'org.example.oms.integration.LockTimeoutIntegrationTest'` passes
- [x] **T-6** Knowledge base: command log (how it is written), transaction pattern (Outcomes, boundary, open-in-view), exception handling if it describes the write, `log.md` (R-2 closed) (AC-1, AC-3)
  - files: oms-knowledge-base/domain/model/command-log.md, oms-knowledge-base/architecture/patterns/transaction-handling.md, oms-knowledge-base/framework/exception-handling.md, oms-knowledge-base/log.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base`, `node tools/okf-check/check-kb-refs.mjs .` and `node tools/docs-check/docs-check.mjs --root .` report no errors
- [x] **T-8** A failed rollback after a refusal still writes the REFUSED row (revised D5): failing `CommandDispatcherTest#rollbackFailureAfterARefusalStillLogsTheRefusal`, then the dispatcher (AC-6)
  - files: oms-core/src/main/java/org/example/oms/service/command/CommandDispatcher.java, oms-core/src/test/java/org/example/oms/service/command/CommandDispatcherTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.command.CommandDispatcherTest'` passes, the new test seen failing first
- [x] **T-9** AC-1's tests as the proposal states them: REST with an `OrderAcceptCmd` for a `LIVE` order; the Kafka refusal shown acknowledged (`oms.commands.consumed{outcome=refused}` grows, one row after a quiet window); the no-op transaction manager of the listener and controller tests as one helper (AC-1)
  - files: oms-core/src/test/java/org/example/oms/integration/CommandLogOneConnectionIntegrationTest.java, oms-core/src/test/java/org/example/oms/config/CommandListenerTest.java, oms-core/src/test/java/org/example/oms/api/CommandControllerWebMvcTest.java, oms-core/src/test/java/org/example/oms/service/command/NoTransactions.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.CommandLogOneConnectionIntegrationTest'` and `./gradlew test --tests 'org.example.oms.config.CommandListenerTest' --tests 'org.example.oms.api.CommandControllerWebMvcTest'` pass
- [x] **T-10** Wording after the review: `kafka-messaging.md` (dispatch and the command log), `oms-core/README.md` (dispatcher paragraph), the command log page (a failed rollback still logs) (AC-3)
  - files: oms-knowledge-base/architecture/patterns/kafka-messaging.md, oms-core/README.md, oms-knowledge-base/domain/model/command-log.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base`, `node tools/okf-check/check-kb-refs.mjs .` and `node tools/docs-check/docs-check.mjs --root .` report no errors
- [x] **T-7** Full verification (AC-7)
  - files: none
  - verify: `node specs/tools/spec.mjs verify SPEC-0137` exits 0

## Notes

T-1 and T-2 are written before T-3 and must be seen failing against the current dispatcher.

T-1, seen failing on the current dispatcher (2026-12-17 14:44, 4 of 4):
- `refusedRestCommandIsLoggedOnOneConnection`: answered in 2.07 s (waited the 2 s connection timeout for a second connection).
- `failedRestCommandIsLoggedOnOneConnection`: answered in 2.53 s (lock limit 0.5 s + the 2 s wait).
- `refusedKafkaCommandIsLoggedOnOneConnection`: no row within a minute (the write failed every time).
- `orderIsUnlockedWhenTheRowIsWritten`: at the REFUSED write a transaction was active and the order row was locked (55P03 on `FOR UPDATE NOWAIT`).

T-2: the new unit tests were red as a compile failure (the dispatcher had no transaction-manager constructor yet), then green after T-3. Added beyond the design's list: `appliedRowIsWrittenInsideTheTransaction`. `refusalAfterAGlobalRollbackOnlyRollsBackQuietly` uses Spring's own `AbstractPlatformTransactionManager` commit logic. With the refusal's `status.setRollbackOnly()` removed it fails with `UnexpectedRollbackException` (checked 2026-12-17, then restored). `CommandListenerTest` and `CommandControllerWebMvcTest` build a real dispatcher; they now pass a no-op transaction manager.

T-3: `CommandDispatcherTest` 34 tests and `CommandLogOneConnectionIntegrationTest` 4 tests pass; `CommandListenerTest` 47 and `CommandControllerWebMvcTest` 27 pass.

T-8..T-10 were added after the independent review (design revised 2026-12-17); T-7 stays last.
T-8: `rollbackFailureAfterARefusalStillLogsTheRefusal` seen failing (refused never invoked), then 35 tests pass. T-9: the REST answer's message is "Order acceptance failed: " + the row's reason, so the test asserts it contains the reason; 4 tests pass, and the listener and controller tests pass (47, 27).
