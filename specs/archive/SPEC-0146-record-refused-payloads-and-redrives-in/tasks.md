# Tasks — SPEC-0146: Record refused payloads and redrives in command log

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

- [x] **T-1** Extend `CommandLogContractTest#theCommandLogDtoCarriesThePayloadAndTheNewValues` failing. Then add to `oms-query-api.yml` the property `payload` on `CommandLogEntryDto`, `REDRIVE` to `CommandSource` and `FORBIDDEN` to `CommandOutcome`, with the descriptions of the design, and regenerate (AC-10)
  - files: oms-contracts/src/main/openapi/oms-query-api.yml, oms-contracts/src/test/java/org/example/common/contracts/CommandLogContractTest.java
  - verify: `cd oms-contracts && ./gradlew build` passes, with `CommandLogContractTest` in the run
- [x] **T-2** Write `LiquibaseMigrationIntegrationTest#commandLogRowsKeepTheirValuesAndGetAnEmptyPayload` failing (rows inserted at the tag before the changelog are unchanged after it, `payload` null). Then add the changelog with the next free number (the tag changeset, then `payload jsonb` on `command_log` with its rollback, no context), include it in `db.changelog-master.yaml`, and add the `payload` field to `CommandLogEntry`, mapped like `OrderEvent.changes` (AC-11)
  - files: oms-core/src/main/resources/db/changelog/031-command-log-payload.yaml, oms-core/src/main/resources/db/changelog/db.changelog-master.yaml, oms-core/src/main/java/org/example/oms/model/CommandLogEntry.java, oms-core/src/test/java/org/example/oms/integration/LiquibaseMigrationIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.LiquibaseMigrationIntegrationTest'` passes
- [x] **T-3** Write `CommandLogWriterTest#anOversizedPayloadIsNotStored` and `CommandLogIntegrationTest#aRefusedRestCommandKeepsItsPayload`, `#aRefusedKafkaCommandKeepsItsPayload`, `#aFailedCommandKeepsItsPayload` and `#anAppliedCommandHasNoPayload` failing. Then make `CommandLogWriter.entry(...)` fill the payload for REFUSED and FAILED rows with the command as `CommandJsonConverter` writes it, leave it empty for APPLIED, and for a payload over 32,768 characters or a command that cannot be written store none and end the reason with the suffix of the design (AC-1, AC-2, AC-3, AC-4)
  - files: oms-core/src/main/java/org/example/oms/service/commandlog/CommandLogWriter.java, oms-core/src/test/java/org/example/oms/service/commandlog/CommandLogWriterTest.java, oms-core/src/test/java/org/example/oms/integration/CommandLogIntegrationTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.commandlog.CommandLogWriterTest'` and `./gradlew integrationTest --tests 'org.example.oms.integration.CommandLogIntegrationTest'` pass
- [x] **T-4** Write `CommandAuthorizationIntegrationTest#aForbiddenCommandLeavesOneRow` failing (`403`; one row with outcome `FORBIDDEN`, the type, order id, principal, payload and a reason naming the role; no event). Then add `CommandOutcome.FORBIDDEN` and `CommandLogWriter.forbidden(command, origin, orderId, reason)` through `writeOnItsOwn`, and call it in `CommandController` where `commandAuthorizer.authorize` throws, before rethrowing (AC-5)
  - files: oms-core/src/main/java/org/example/oms/model/CommandOutcome.java, oms-core/src/main/java/org/example/oms/service/commandlog/CommandLogWriter.java, oms-core/src/main/java/org/example/oms/api/CommandController.java, oms-core/src/test/java/org/example/oms/integration/CommandAuthorizationIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.CommandAuthorizationIntegrationTest'` passes
- [x] **T-5** Write `RedriveAuditTest#aCommandRedriveWritesARow`, `#aRefusedRedriveWritesARow` (parameterised over the six outcomes), a case for a failing row write (the log line and counter stay, nothing is thrown) and `OutboxRedriveServiceTest#aRedrivenRowIsAuditedWithItsOrder` failing. Then add `CommandSource.REDRIVE` and `CommandLogWriter.redrive(kind, target, outcome, principal, detail, orderId)` writing the row of the design's table, give `RedriveAudit.record` the order id as a last argument and call the writer after its log line and counter; `OutboxRedriveService` passes the row's order id, `CommandRedriveService` passes null (AC-6, AC-7, AC-8)
  - files: oms-core/src/main/java/org/example/oms/model/CommandSource.java, oms-core/src/main/java/org/example/oms/service/commandlog/CommandLogWriter.java, oms-core/src/main/java/org/example/oms/admin/RedriveAudit.java, oms-core/src/main/java/org/example/oms/admin/OutboxRedriveService.java, oms-core/src/main/java/org/example/oms/admin/CommandRedriveService.java, oms-core/src/test/java/org/example/oms/admin/RedriveAuditTest.java, oms-core/src/test/java/org/example/oms/admin/OutboxRedriveServiceTest.java, oms-core/src/test/java/org/example/oms/admin/CommandRedriveServiceTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.admin.*'` passes
- [x] **T-6** Add `CommandLogIntegrationTest#aDeadLetterRedriveIsInTheCommandLog` and `#anOutboxRedriveIsInTheCommandLog` (through the redrive endpoints: one `REDRIVE` row each, with type, target, operator, and the order id for the outbox row) and `#aFailingLogWriteDoesNotChangeARefusal` (with the command-log write refused: same status and body for a refused and for a forbidden command, and `oms_command_log_write_failures_total` rises by 1 each). They should pass on the code of T-3 to T-5; fix what they find (AC-6, AC-8, AC-9)
  - files: oms-core/src/test/java/org/example/oms/integration/CommandLogIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.CommandLogIntegrationTest'` passes
- [x] **T-7** Write `OrderCommandQueryIntegrationTest#refusedAndForbiddenCommandsAreReturnedWithTheirPayload` failing (both rows with `payload`; a caller not entitled to the order gets the existing refusal). Then map `payload` in `CommandLogEntryDtoMapper` the way `OrderEventDtoMapper` maps `changes` (AC-10)
  - files: oms-core/src/main/java/org/example/oms/mapper/CommandLogEntryDtoMapper.java, oms-core/src/test/java/org/example/oms/integration/OrderCommandQueryIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.OrderCommandQueryIntegrationTest'` passes
- [x] **T-8** Write the oms-ui test `shows a forbidden command and a redrive row with their labels` in `OrderHistory.test.tsx` failing. Then add `FORBIDDEN` to `ENTRY_CLASS` and `OUTCOME_CLASS` in `OrderHistory.tsx` with the classes `history-entry--forbidden` and `history-outcome--forbidden` (the design system's warning colour, in `OrderHistory.scss`), give a `REDRIVE` row the title "Redriven by an operator", and list the four outcomes in the comment in `types.ts` (AC-12)
  - files: oms-ui/frontend/src/components/OrderHistory.tsx, oms-ui/frontend/src/components/OrderHistory.scss, oms-ui/frontend/src/components/OrderHistory.test.tsx, oms-ui/frontend/src/types/types.ts
  - verify: `cd oms-ui/frontend && npm test -- OrderHistory` and `npm run lint` pass
- [x] **T-9** Update the knowledge base: `domain/model/command-log.md` (the payload and its size limit, FORBIDDEN, REDRIVE rows and their columns, rows without an order id), `domain/interfaces/query-api.md` (the property and enum values), `infrastructure/observability.md` (redrive runbook: the command log is the lasting record), the technical debt register (new entry: retention of command-log rows without an order), `architecture-review-2026-12-16.md` and `log.md` (R-9 and R-11 closed), and the order history description under `ui/` if it lists outcome labels (AC-5, AC-6)
  - files: oms-knowledge-base/domain/model/command-log.md, oms-knowledge-base/domain/interfaces/query-api.md, oms-knowledge-base/infrastructure/observability.md, oms-knowledge-base/architecture/technical-debt/technical-debt-register.md, oms-knowledge-base/architecture/assessments/architecture-review-2026-12-16.md, oms-knowledge-base/log.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0
- [x] **T-10** Run spec verify (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-9, AC-10, AC-11, AC-12)
  - files: none
  - verify: `node specs/tools/spec.mjs verify SPEC-0146` exits 0

## Notes

- The changelog takes the next free number when the task is done; `031` in T-2 assumes SPEC-0142
  or SPEC-0143 has taken 030. The file name, the changeset ids and the tag carry the same number.
- After T-1, build oms-contracts with `./gradlew clean build` if the generated DTO does not show
  the new property (stale generated sources).
- SPEC-0141, SPEC-0145 and SPEC-0150 change `CommandController` and the dispatcher too. The ticket
  is implemented in the oms-core lane, one ticket at a time.
- Implemented with changelog `032`: SPEC-0143 took 031.
- Two of the design's integration tests are in the class whose world has Kafka:
  `CommandLogKafkaIntegrationTest#aRefusedKafkaCommandKeepsItsPayload` and
  `CommandRedriveIntegrationTest#aDeadLetterRedriveIsInTheCommandLog`. `CommandLogIntegrationTest` runs
  with Kafka off, where no dead letter can be redriven.
- A payload with a NUL character is not stored either: `jsonb` refuses it, and the whole row, which was
  written before this ticket, would have been lost
  (`CommandLogIntegrationTest#aPayloadTheDatabaseCannotHoldIsLeftOutOfTheRow`).
- `OrderEventDtoMapper` maps the source `REDRIVE` to an error: no event has it, and the event contract
  stays as it was.
- The description of the command API's `403` said "Nothing was applied or logged"; it now names the
  command log. No other change to `oms-cmd-api.yml`.
- AC-10's refusal for a caller not entitled to the order is the existing
  `QueryEntitlementIntegrationTest` (the `/commands` cases).
- The review page `architecture-review-2026-12-16.md` is a point-in-time document and is not rewritten;
  `log.md` records R-9 and R-11 as closed.
- After the independent review: ids are stored cut to 255 characters and without control characters, so
  a refused caller cannot lose its own row
  (`CommandAuthorizationIntegrationTest#aForbiddenCommandWithAnUnstorableIdStillLeavesARow`);
  `OutboxRedriveService` runs its reset in a `TransactionTemplate` and audits after it, so the row needs no
  second connection (`CommandLogOneConnectionIntegrationTest#anOutboxRedriveIsLoggedOnOneConnection`); the
  mapping of a redrive to its row is in `RedriveAudit`, so the command-log package does not depend on `admin`.
  `CommandLogWriter.redrive` therefore takes the type, outcome and reason instead of the redrive's enums.
- The first verify failed on one gate command only: oms-ui's `..\gradlew.bat -p .. check` cannot run on
  Linux. The maintainer applied `gate-config.patch` to `specs/config.json`: the same three checks, run from
  `oms-ui`.
