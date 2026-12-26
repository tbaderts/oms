# Tasks — SPEC-0150: Refuse over-long command strings before the database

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

- [x] **T-1** Write `StringLengthContractTest#everyCommandStringHasAMaxLength` failing in oms-contracts (by reflection, as `DecimalPrecisionContractTest` does: every `String` property of every `Command` subtype and its nested models has `@Size` with a `max` below `Integer.MAX_VALUE` on its getter). Then add `maxLength` to every plain string of `oms-cmd-api.yml` as in the design's table (64 for `Command.type`, 255 for the others) and regenerate (AC-6)
  - files: oms-contracts/src/main/openapi/oms-cmd-api.yml, oms-contracts/src/test/java/org/example/common/contracts/StringLengthContractTest.java
  - verify: `cd oms-contracts && ./gradlew clean build` passes, with `StringLengthContractTest` in the run
- [x] **T-2** Write `CommandControllerWebMvcTest#anOverLongClOrdIdIsRefusedWith400` and `#anOverLongFillStringIsRefusedWith400` (parameterised: `execution.execId`, `execution.lastMkt`, `execution.execRefId`). With the regenerated models they should pass without a code change; if one fails, the model lacks its `@Size` and T-1 is corrected (AC-1, AC-3)
  - files: oms-core/src/test/java/org/example/oms/api/CommandControllerWebMvcTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.api.CommandControllerWebMvcTest'` passes
- [x] **T-3** Write `ErrorClassifierTest#aDatabaseDataExceptionIsNotRetryable` (`22001`, `22003`, `22007`, `22P02`, directly, as a cause and as a next exception) and `#transientDatabaseErrorsStayRetryable` (`55P03`, `40P01`, `40001`, `08006`, and an `SQLException` without a state) failing in oms-kafka-errors. Then make `ErrorClassifier.isNotRetryable` treat an SQLState that starts with `22` as not retryable (AC-8, AC-9)
  - files: oms-kafka-errors/src/main/java/org/example/kafka/errors/ErrorClassifier.java, oms-kafka-errors/src/test/java/org/example/kafka/errors/ErrorClassifierTest.java
  - verify: `cd oms-kafka-errors && ./gradlew check` passes
- [x] **T-4** Write `CommandStringLimitsTest#theKafkaReasonNamesTheFieldAndLimitRestReports` and `#otherConstraintsAreNotReported` failing. Then add the component `CommandStringLimits` in `service/command` with `violations(Command)`: the `@Size` violations whose value is a string longer than the annotation's `max`, as `path: message` joined by `; ` (AC-10)
  - files: oms-core/src/main/java/org/example/oms/service/command/CommandStringLimits.java, oms-core/src/test/java/org/example/oms/service/command/CommandStringLimitsTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.command.CommandStringLimitsTest'` passes
- [x] **T-5** Write `CommandDispatcherTest#anOverLongStringIsRefusedBeforeTheTransaction` and `CommandLogWriterTest#overLongIdsAreCutToTheirColumns` failing (create `CommandLogWriterTest` unless an earlier ticket has). Then call `limits.violations(command)` first in `CommandDispatcher.dispatch`, before `beforeTransaction.prepare`, and return a `Refused` with the reason `Validation failed: …` after writing its REFUSED row; make `CommandLogWriter.entry(...)` cut `commandId`, `orderId` and `principal` to 255 and `type` to 64 characters, with constants on `CommandLogEntry` (AC-4, AC-5)
  - files: oms-core/src/main/java/org/example/oms/service/command/CommandDispatcher.java, oms-core/src/main/java/org/example/oms/service/commandlog/CommandLogWriter.java, oms-core/src/main/java/org/example/oms/model/CommandLogEntry.java, oms-core/src/test/java/org/example/oms/service/command/CommandDispatcherTest.java, oms-core/src/test/java/org/example/oms/service/commandlog/CommandLogWriterTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.command.CommandDispatcherTest' --tests 'org.example.oms.service.commandlog.CommandLogWriterTest'` passes
- [x] **T-6** Write `CommandStringLimitsIntegrationTest` (new class in `org.example.oms.integration`): `aRefusedCreateWritesNothing`, `aClOrdIdAtTheLimitIsStoredUnchanged`, `anOverLongClientRequestOverKafkaIsRefusedOnce` (one REFUSED row naming `order.text` and `255`; `refused` rises by 1 and `failed` by 0; a valid create on the same key is applied within 5 seconds), `anOverLongFillOverKafkaIsDeadLetteredAtOnce` (one delivery, the reason names `execution.execId`) and `aDataExceptionIsDeadLetteredOnItsFirstFailure` (a spied processor throwing `DataIntegrityViolationException` over an `SQLException` with state `22001`). They should pass on the code of T-1 to T-5; fix what they find (AC-1, AC-2, AC-4, AC-5, AC-8)
  - files: oms-core/src/test/java/org/example/oms/integration/CommandStringLimitsIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.CommandStringLimitsIntegrationTest' --tests 'org.example.oms.integration.VenueFactRefusalIntegrationTest'` passes
- [x] **T-7** Write `CommandStringColumnsTest#aShortenedColumnIsReported` and `#aPropertyWithoutColumnsIsReported` (unit, on the static `drift(limits, columnLengths)`) and `CommandStringColumnsIntegrationTest#noLimitIsAboveItsColumn` failing. Then write the comparison and the table `COLUMNS`: for every string property path of every command model (found by reflection from the subtypes of `Command`) the columns it is stored in, or `NOT_STORED`; the integration test reads `character_maximum_length` from `information_schema.columns` of the migrated database (AC-7)
  - files: oms-core/src/test/java/org/example/oms/integration/CommandStringColumnsIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/CommandStringColumnsTest.java, oms-core/src/test/java/org/example/oms/integration/CommandStringColumns.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.CommandStringColumnsTest'` and `./gradlew integrationTest --tests 'org.example.oms.integration.CommandStringColumnsIntegrationTest'` pass
- [x] **T-8** Update the knowledge base: `domain/interfaces/command-api.md` (every string has a limit, the table of limits, the answer on REST and on Kafka), `framework/validation-engine.md` (the length check before the pipeline; it is the only bean validation on the Kafka path, and required fields are not checked there), `architecture/patterns/kafka-messaging.md` (error policy table: SQLState class 22 is not retryable), `domain/model/command-log.md` (ids are cut to their columns), `log.md` (AC-10)
  - files: oms-knowledge-base/domain/interfaces/command-api.md, oms-knowledge-base/framework/validation-engine.md, oms-knowledge-base/architecture/patterns/kafka-messaging.md, oms-knowledge-base/domain/model/command-log.md, oms-knowledge-base/log.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0
- [x] **T-9** Run spec verify (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-9, AC-10)
  - files: none
  - verify: `node specs/tools/spec.mjs verify SPEC-0150` exits 0

## Notes

- T-1 uses `clean build` in oms-contracts, so no stale generated model survives. If the generated
  getter of a property has no `@Size` although the contract has a `maxLength` (an inherited or
  referenced property), stop and reopen the design; do not add the annotation by hand.
- `CommandStringColumnsTest` (unit) sits in the `integration` package next to the test it serves
  but carries no `integration` tag; it runs with `./gradlew test`.
- oms-kafka-errors is a shared library: its change is checked by `./gradlew check` there, which
  also fails if a copy of an error-policy class reappears in a service.
- SPEC-0141, SPEC-0145 and SPEC-0146 change the dispatcher, the controller and the command-log
  writer too. The ticket is implemented in the oms-core lane, one ticket at a time.
- **Deviation from the design: `commandId` goes from 64 to 255 in the contract.** The design left it at 64,
  but its column is 255, `message-api.md` promises Kafka producers 255, and the ids that the simulator and
  the scheduler jobs derive contain the order id, which may have 255. At 64 the Kafka check would refuse
  commands that are applied today, which the proposal rules out ("no value that is stored today is
  refused"). Widening a request limit is compatible.
- **Deviation, decided by the requester on 2026-12-26:** the free `text` of a lifecycle command over Kafka is
  not refused for its length. The design's table would have made it a dead letter that holds its order
  (SPEC-0149), against the proposal's "no value that is stored today is refused" and FR-011. The text is
  cut where it is stored, as before. REST refuses it, as before.
- After the review: `CommandOrigin` cuts the principal (a Kafka header's `producer`) to 255, because
  `order_events.principal` holds it; `JobCommandIds` cuts a long order id in the jobs' command ids, which
  would otherwise be refused without a failure being counted; the drift test names every text column of
  the tables a command is stored in.
- `commandId` and `orderId` were already cut in the command log since SPEC-0146; T-5 adds `type` and
  `principal`, also for a redrive's row.
- `CommandAuthorizationIntegrationTest#aForbiddenCommandWithAnUnstorableIdStillLeavesARow` (SPEC-0146) sent an
  id of over 300 characters and expected 403. The body is validated before the role, so it is a 400 now.
