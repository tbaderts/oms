# Tasks — SPEC-0141: Log one fact line per command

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
> - [x] **T-1** Imperative summary (AC-1, AC-2)
>   - files: path/one.java, path/two.yaml
>   - verify: `./gradlew test --tests 'org.example.oms…SomeTest'` passes
> ```
>
> Every AC must be covered by at least one task, and every task needs a `verify:` line. Tasks may
> be added during implementation; record why under Notes.

## Tasks

- [x] **T-1** Add the test helper `CommandPathLog`: a Logback `ListAppender` on the command-path loggers of the design's Test Strategy, giving each captured event's level, message, MDC and throwable, with `start()`, `stop()` and `clear()`. Prove it with `CommandPathLogTest#capturesLevelMessageMdcAndThrowable` (AC-1)
  - files: oms-core/src/test/java/org/example/oms/support/CommandPathLog.java, oms-core/src/test/java/org/example/oms/support/CommandPathLogTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.support.CommandPathLogTest'` passes
- [x] **T-2** Write `CommandMdcTest#closingRestoresWhatWasThere` failing (the four keys, a null value is not put, a nested scope puts the outer values back, `orderId(id)` sets the key inside an open scope). Then add `CommandMdc` with `open(commandType, commandId, correlationId, orderId)`, `Scope.close()` and `orderId(String)` (AC-8)
  - files: oms-core/src/main/java/org/example/oms/service/command/CommandMdc.java, oms-core/src/test/java/org/example/oms/service/command/CommandMdcTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.command.CommandMdcTest'` passes
- [x] **T-3** Write `CommandFactsTest` failing (`createNamesAccountSymbolSideAndQuantity`, `fillNamesExecIdQuantitiesAndState`, one case each for a replace, a placement, a bust and "every other command"; null prints as `-`, decimals with `toPlainString()`). Then add `CommandFacts.of(command, result)`, set `ProcessorResult.order` in all five processors from the order their pipeline saved, give `CommandDispatch.Applied` the last component `String facts` (the five-component constructor stays and passes an empty string), and pass the facts in `CommandRegistrations` (AC-1, AC-2)
  - files: oms-core/src/main/java/org/example/oms/service/command/CommandFacts.java, oms-core/src/main/java/org/example/oms/service/command/CommandDispatch.java, oms-core/src/main/java/org/example/oms/service/command/CommandRegistrations.java, oms-core/src/main/java/org/example/oms/service/ProcessorResult.java, oms-core/src/main/java/org/example/oms/service/lifecycle/OrderLifecycleCommandProcessor.java, oms-core/src/main/java/org/example/oms/service/place/OrderPlaceCommandProcessor.java, oms-core/src/main/java/org/example/oms/service/execution/ExecutionLifecycleCommandProcessor.java, oms-core/src/test/java/org/example/oms/service/command/CommandFactsTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.command.*'` passes
- [x] **T-4** Write `CommandDispatcherTest#aRefusalLogsOneWarnWithItsReason`, `#aFaultLogsOneErrorWithItsStackTrace`, `#aConcurrencyFailureLogsOneWarnWithoutStackTrace` and `#theNextCommandOnTheThreadStartsWithoutTheFirstOnesIds` failing, plus a case each for the applied, repeated and unsupported lines. Then make `CommandDispatcher.dispatch` open the `CommandMdc` scope around everything it does and log the outcome line of the design's table once the transaction has ended (applied after the commit; every exception that leaves `dispatch`, with `CommandBackOffs.isConcurrencyFailure` choosing WARN without or ERROR with the stack trace). `AssignOrderIdTask` calls `CommandMdc.orderId(id)`, and the dispatcher sets the order id from the outcome before the line. `CommandListener` no longer touches the MDC (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8)
  - files: oms-core/src/main/java/org/example/oms/service/command/CommandDispatcher.java, oms-core/src/main/java/org/example/oms/service/command/tasks/AssignOrderIdTask.java, oms-core/src/main/java/org/example/oms/config/CommandListener.java, oms-core/src/test/java/org/example/oms/service/command/CommandDispatcherTest.java, oms-core/src/test/java/org/example/oms/config/CommandListenerTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.command.CommandDispatcherTest' --tests 'org.example.oms.config.CommandListenerTest'` passes
- [x] **T-5** Write `CommandLogLinesIntegrationTest` failing: `anAcceptedCreateLogsOneInfoLine`, `anAppliedFillOverKafkaLogsOneInfoLine`, `aRefusedCommandLogsOneWarn` (REST and Kafka), `aRepeatedFillLogsOneInfoLine` and `aFullLifecycleLogsOneLinePerCommand`. Then remove or move to DEBUG the lines of the design's part 4 on the applied and refused paths: `CommandController` (`Received command`, `Command refused`), `CommandListener` (`New command`, `Processed`, `refused`), the five processors, `TaskOrchestrator`'s step lines, every INFO and WARN line of the tasks in `command/tasks`, `execution/tasks`, `lifecycle/tasks`, `place/tasks` and `tree`, `PreTradeLimitService`, `OrderEventAppender` (`Recorded`) and `MessagePublisher` (`Published`). The lines of the error policy and about the system stay. Adapt `CommandListenerKafkaIntegrationTest`, `TaskOrchestratorObservationTest` and `RedriveAuditTest` where they assert a changed line (AC-1, AC-2, AC-3, AC-4)
  - files: oms-core/src/main/java/org/example/oms/api/CommandController.java, oms-core/src/main/java/org/example/oms/config/CommandListener.java, oms-core/src/main/java/org/example/common/orchestration/TaskOrchestrator.java, oms-core/src/main/java/org/example/oms/service/OrderEventAppender.java, oms-core/src/main/java/org/example/oms/service/MessagePublisher.java, oms-core/src/main/java/org/example/oms/service/limits/PreTradeLimitService.java, oms-core/src/main/java/org/example/oms/service/command/OrderCreateCommandProcessor.java, oms-core/src/main/java/org/example/oms/service/execution/ExecutionCommandProcessor.java, oms-core/src/main/java/org/example/oms/service/execution/ExecutionLifecycleCommandProcessor.java, oms-core/src/main/java/org/example/oms/service/lifecycle/OrderLifecycleCommandProcessor.java, oms-core/src/main/java/org/example/oms/service/place/OrderPlaceCommandProcessor.java, oms-core/src/main/java/org/example/oms/service/command/tasks, oms-core/src/main/java/org/example/oms/service/execution/tasks, oms-core/src/main/java/org/example/oms/service/lifecycle/tasks, oms-core/src/main/java/org/example/oms/service/place/tasks, oms-core/src/main/java/org/example/oms/service/tree, oms-core/src/test/java/org/example/oms/integration/CommandLogLinesIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/CommandListenerKafkaIntegrationTest.java, oms-core/src/test/java/org/example/common/orchestration/TaskOrchestratorObservationTest.java, oms-core/src/test/java/org/example/oms/admin/RedriveAuditTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.CommandLogLinesIntegrationTest' --tests 'org.example.oms.integration.CommandListenerKafkaIntegrationTest'` and `./gradlew test --tests 'org.example.common.orchestration.*' --tests 'org.example.oms.admin.RedriveAuditTest'` pass
- [x] **T-6** Write `CommandLogLinesIntegrationTest#aTaskThatThrowsLogsOneError` (REST and Kafka, a task replaced by one that throws `NullPointerException`), `#aLockTimeoutThatIsRetriedLogsOneWarn` (the order's row locked by a second connection, as in `LockTimeoutIntegrationTest`) and `GlobalExceptionHandlerTest#anErrorOutsideADispatchIsStillLoggedAtError` failing. Then: `TaskOrchestrator`'s `Task … failed` and `Pipeline … failed outside its tasks` go to DEBUG with the message only, and `Pipeline stopped due to task failure` to DEBUG; `CommandController` marks the request with `oms.command.logged` when `dispatch` throws and rethrows; `GlobalExceptionHandler` logs `Unexpected error`, `Concurrent modification` and `Constraint violation` at DEBUG for a marked request and as today otherwise; `OrderExpiryService`'s three per-order lines go to DEBUG without the stack trace; the retry listener's per-attempt WARN in `KafkaConsumerConfig` goes to DEBUG, its ERROR when the retries are used up stays (AC-5, AC-6)
  - files: oms-core/src/main/java/org/example/common/orchestration/TaskOrchestrator.java, oms-core/src/main/java/org/example/oms/api/CommandController.java, oms-core/src/main/java/org/example/oms/api/GlobalExceptionHandler.java, oms-core/src/main/java/org/example/oms/service/endofday/OrderExpiryService.java, oms-core/src/main/java/org/example/oms/config/KafkaConsumerConfig.java, oms-core/src/test/java/org/example/oms/integration/CommandLogLinesIntegrationTest.java, oms-core/src/test/java/org/example/oms/api/GlobalExceptionHandlerTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.CommandLogLinesIntegrationTest'` and `./gradlew test --tests 'org.example.oms.api.GlobalExceptionHandlerTest'` pass
- [x] **T-7** Add `CommandLogLinesIntegrationTest#everyLineOfADispatchCarriesTheIds` (REST, Kafka and `OrderExpiryService`, with the command-path loggers at DEBUG: every captured event of a dispatch has `commandType` and `orderId` in its MDC, for a create from the id's assignment on, and `commandId` and `correlationId` when the command has them). It should pass on the code of T-4; a line without the ids is logged outside the scope and is moved inside or fixed (AC-7)
  - files: oms-core/src/test/java/org/example/oms/integration/CommandLogLinesIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.CommandLogLinesIntegrationTest'` passes
- [x] **T-8** Write `CommandPayloadLogIntegrationTest#thePayloadLineReplaysAsTheSameCommand` (REST create and Kafka accept, logger at DEBUG: one line per command that parses as JSON; posted to `/api/command/execute` after the tables are emptied, it is accepted and the order equals the first in its business fields) and `#noPayloadAtTheDefaultLevel` failing. Then log the command's JSON with the logger `oms.command.payload` in the dispatcher, inside the MDC scope and before the transaction, guarded by `isDebugEnabled()`, written with the application's `JsonMapper`. Set `logging.level.oms.command.payload: ${OMS_COMMAND_PAYLOAD_LOG:INFO}` in `application.yml` and `OMS_COMMAND_PAYLOAD_LOG: DEBUG` on `oms-core` in the root `docker-compose.yml`; list the variable in `oms-core/README.md` (AC-9, AC-10)
  - files: oms-core/src/main/java/org/example/oms/service/command/CommandDispatcher.java, oms-core/src/main/resources/application.yml, docker-compose.yml, oms-core/README.md, oms-core/src/test/java/org/example/oms/integration/CommandPayloadLogIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.CommandPayloadLogIntegrationTest'` passes, and `docker compose config` exits 0
- [x] **T-9** Update the knowledge base: `architecture/patterns/logging-and-tracing.md` (the outcome lines and formats, the levels on the command path, the MDC keys and who sets them, the payload logger and how a line is replayed, the rule that a task logs at DEBUG and the dispatcher logs the outcome, the removed lines), `infrastructure/observability.md` Logs (the Loki queries by `orderId`, `commandId` and `commandType` and for the payload lines, tried against the running stack once oms-core is rebuilt; the switch `OMS_COMMAND_PAYLOAD_LOG`), `log.md` (R-23 and R-13 closed) (AC-7, AC-9)
  - files: oms-knowledge-base/architecture/patterns/logging-and-tracing.md, oms-knowledge-base/infrastructure/observability.md, oms-knowledge-base/log.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0, and the page's Loki query for payload lines returns at least one line from the rebuilt `oms-core` container after one order is created
- [x] **T-10** Run spec verify (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-9, AC-10)
  - files: none
  - verify: `node specs/tools/spec.mjs verify SPEC-0141` exits 0

## Notes

- T-5 is the large task: it changes log levels in many small classes, and each change is one word.
  It is kept as one task because the sweep test (`aFullLifecycleLogsOneLinePerCommand`) is what
  proves it, and it only turns green when every line is done.
- Before T-5 and T-6, search `oms-core/scripts`, `oms-core/grafana` and `mission-control` again for
  the texts of the lines that go away; the design found none on 2026-12-19.
- T-9's Loki check needs the compose stack with a rebuilt oms-core
  (`docker compose up -d --build oms-core`). It restarts one service and deletes nothing.
- SPEC-0145, SPEC-0146 and SPEC-0150 change the dispatcher and the controller too. The ticket is
  implemented in the oms-core lane, one ticket at a time.

### Found while implementing (2026-12-24)

- **The design's search missed one dependency.** `oms-core/scripts/lgtm-smoke-test.ps1` waited for
  `Processed OrderAcceptCmd` in Loki, a line this ticket removes. It now waits for
  `OrderAcceptCmd applied`; the new query was tried in Loki against an accept of the simulator.
- **`EndOfDayService`** logged each failed close at ERROR besides the dispatcher's line, as
  `OrderExpiryService` did. Its per-order lines go to DEBUG too.
- **`GlobalExceptionHandler`**: for a marked request, `Bad request`, `Invalid state transition` and
  `Duplicate command` go to DEBUG as well, or a refusal over REST would have two WARN lines (AC-3).
- **AC-10's test checks the `clOrdId`, not the account.** AC-1 puts the account in the applied line,
  so the design's "no line contains the account" cannot hold.
- **The concurrency line** names the class of the most specific cause, because that is where the
  database says "lock timeout". Line breaks in a reason are collapsed, so a line stays one line.
- **A payload that cannot be written as JSON** logs a WARN and never fails the command.
- **Lines about the system stay** on the command path: an unknown venue, the price source and its
  circuit breaker. They are not about the command's outcome.
- **T-9's refused-fill query** was tried with `commandType="OrderCreateCmd"`: the development client
  may not send fills. Only the type differs.

### After the independent review (2026-12-24)

- **A create that is not applied names its `clOrdId`** after the `orderId`. The design's format left
  such a line with `orderId=-` and often nothing that says which client order it was.
- **A create that brings its own `orderId`** has it in the MDC from the start (AC-7). The command log
  is unchanged.
- **`ConcurrencyFailures`** holds the check the design took from `CommandBackOffs`, so that
  `service.command` does not depend on `config`.
- **Line breaks in the MDC ids are collapsed**: the console prints them in every line, and a client
  chooses them.
- **`Price service has no quote for …` goes to DEBUG**: the refusal's reason says the same.
- **A refused fact of the venue over Kafka has two WARN lines**: the refusal (dispatcher) and where the
  record went (error policy). Comments and the knowledge base said one.
- **`OtlpExportIntegrationTest#logRecordsCarryTraceAndMdc`** waited for the listener's removed
  `Processed OrderAcceptCmd from Kafka`; the full run found it. It now waits for the dispatcher's line.
