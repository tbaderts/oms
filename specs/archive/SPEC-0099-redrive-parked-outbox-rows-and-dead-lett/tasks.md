# Tasks — SPEC-0099: Redrive parked outbox rows and dead letters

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

### Contracts

- [x] **T-1** Add the two Redrive paths, the `RedriveProblem` response and the `OutboxRedriveResult` / `CommandRedriveResult` schemas to oms-cmd-api.yml (tag `Redrive`, paths relative to `/api/command`), bump `info.version` one minor above the value SPEC-0097/0098 left, and rebuild oms-contracts (AC-1, AC-4, AC-6)
  - files: oms-contracts/src/main/openapi/oms-cmd-api.yml
  - change: the YAML of the design's Contract Changes; the 403 entries use SPEC-0098's `Forbidden` response if 0098 added one to the cmd API, else `RedriveProblem`. No Avro change
  - verify: `cd oms-contracts && ./gradlew clean build` passes, and its `build/generated` output contains `org/example/common/model/cmd/OutboxRedriveResult.java` and `CommandRedriveResult.java`

- [x] **T-2** Regenerate oms-core's API interfaces and confirm `RedriveApi` is generated without overwriting `AdminApi` (AC-1, AC-4)
  - files: none (generated output only)
  - verify: `cd oms-core && ./gradlew openApiGenerateCmd openApiGenerateQuery compileJava` passes; `oms-core/build/generated` contains `org/example/common/api/RedriveApi.java` with `redriveOutboxMessage` and `redriveDeadLetterCommand`, and `AdminApi.java` still has the SPEC-0075 query operations

### Behaviour: audit

- [x] **T-3** Write `RedriveAuditTest#logsPrincipalKindTargetOutcomeAndCounts` (captured Logback appender, `SimpleMeterRegistry`), see it fail, then add `RedriveAudit` (`Kind`, `Outcome`, `record(kind, target, outcome, principal, detail)`: one `[redrive]` line, INFO for `REDRIVEN` else WARN, MDC `redrive.kind` / `redrive.target` / `redrive.outcome` / `principal`, counter `oms.admin.redrive{kind,outcome}`) until green (AC-7)
  - files: oms-core/src/main/java/org/example/oms/admin/RedriveAudit.java, oms-core/src/test/java/org/example/oms/admin/RedriveAuditTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.admin.RedriveAuditTest'` passes

### Behaviour: outbox redrive

- [x] **T-4** Write `OutboxRedriveServiceTest` (Mockito: `#unknownIdIsNotFound`, `#pendingRowIsConflictAndUnchanged`, `#auditedOncePerOutcome`, `#parkedRowIsUnparkedNudgedAndCountsHeldBehind`), see it fail, then add `OutboxRepository.unpark(long)` (the design's `@Modifying` conditional update) and `countByTopicAndAggregateIdAndIdGreaterThanAndParkedAtIsNull`, `OutboxNotParkedException`, and `OutboxRedriveService.redrive(id, principal)` (`@Transactional`; read the previous `dead_letter_topic` / `parked_at` for the audit detail; `unpark`; on 1 register `OutboxNudge.afterCommit()` and return `OutboxRedriveResult`; on 0 throw `OutboxNotParkedException` if the id exists, else `AdminNotFoundException`; audit exactly once in `try/finally`, unknown exceptions → `ERROR` and rethrown) until green (AC-2, AC-7)
  - files: oms-core/src/main/java/org/example/oms/repository/OutboxRepository.java, oms-core/src/main/java/org/example/oms/admin/OutboxRedriveService.java, oms-core/src/main/java/org/example/oms/admin/OutboxNotParkedException.java, oms-core/src/test/java/org/example/oms/admin/OutboxRedriveServiceTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.admin.OutboxRedriveServiceTest'` passes

### Behaviour: command redrive

- [x] **T-5** Write `DeadLetterReaderIntegrationTest#rawRecordReturnsBytesAndHeaders` and `#rawRecordOutsideOffsetsIsNotFound` (existing class, new methods), see them fail, then add `DeadLetterReader.rawRecord(topic, partition, offset)` from the same pieces as `records()` (group-less consumer, `DEADLINE`, `describeTopics` / `listOffsets`; unknown topic or partition, or offset outside `[earliest, latest)` → `AdminNotFoundException`; unreachable or deadline spent → `DeadLetterUnavailableException`) until green (AC-4, AC-6)
  - files: oms-core/src/main/java/org/example/oms/admin/DeadLetterReader.java, oms-core/src/test/java/org/example/oms/integration/DeadLetterReaderIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.DeadLetterReaderIntegrationTest'` passes

- [x] **T-6** Write `MessagePublisherTest#commandRedriveSendUsesDeadLetterTemplate`, see it fail, then add the interface `org.example.oms.kafka.CommandRedriveSender` and implement it in `MessagePublisher` (`deadLetterTemplate.send(record).thenApply(SendResult::getRecordMetadata)`) until green (AC-4)
  - files: oms-core/src/main/java/org/example/oms/kafka/CommandRedriveSender.java, oms-core/src/main/java/org/example/oms/service/MessagePublisher.java, oms-core/src/test/java/org/example/oms/service/MessagePublisherTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.MessagePublisherTest'` passes

- [x] **T-7** Write `CommandRedriveServiceTest` (Mockito, reader and sender mocked: `#otherTopicIs422WithoutKafka`, `#missingOriginalTopicHeaderIs422`, `#originalTopicNotCommandTopicIs422`, `#unreachableKafkaIs503AndNothingSent`, `#auditedOncePerOutcome`, `#buildsRecordWithOriginalKeyValueAndCleanedHeaders` — key decoded as UTF-8, partition null, every `kafka_dlt-*` header and `dlt-source` / `dlt-service` removed, `oms-redrive-of` added; the sender is verified never called on every refusal), see it fail, then add `NotRedrivableException` and `CommandRedriveService.redrive(topic, partition, offset, principal)` following the design's steps 1–7 (topic check before any Kafka call; `kafka.enabled` check; `rawRecord`; header and null-value checks; send bounded by `DeadLetterReader.DEADLINE`; failure or timeout → `DeadLetterUnavailableException` whose detail says the write may have happened and a retry is safe; audit exactly once in `try/finally`) until green (AC-6, AC-7)
  - files: oms-core/src/main/java/org/example/oms/admin/CommandRedriveService.java, oms-core/src/main/java/org/example/oms/admin/NotRedrivableException.java, oms-core/src/test/java/org/example/oms/admin/CommandRedriveServiceTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.admin.CommandRedriveServiceTest'` passes

### Wiring: API, errors, security, architecture rule

- [x] **T-8** Write `RedriveControllerWebMvcTest` (`#problemTypesForEachRefusal`: 404 `urn:oms:error:not-found`, 409 `urn:oms:error:not-parked`, 422 `urn:oms:error:not-redrivable`, 503 `urn:oms:error:kafka-unavailable`; `#unauthenticatedIs401AndServiceNotCalled`; `#principalFromTokenIsPassedToService`; the slice applies the security chain as SPEC-0097's `SecurityConfigWebTest` does, tokens via spring-security-test `jwt()`), see it fail, then add `RedriveController` (`@RestController`, `@Profile("!query")`, `@RequestMapping("/api/command")`, implements `RedriveApi`; principal from SPEC-0097's `RestPrincipal.current()`; 202 for the outbox, 200 for the command) and the `GlobalExceptionHandler` handlers `OutboxNotParkedException` → 409 "Not Parked" and `NotRedrivableException` → 422 "Not Redrivable" until green (AC-6, AC-7)
  - files: oms-core/src/main/java/org/example/oms/api/RedriveController.java, oms-core/src/main/java/org/example/oms/api/GlobalExceptionHandler.java, oms-core/src/test/java/org/example/oms/api/RedriveControllerWebMvcTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.api.RedriveControllerWebMvcTest'` passes

- [x] **T-9** Write `OperatorAccessIntegrationTest#redriveNeedsOpsRole` (client and venue tokens → 403 `urn:oms:error:forbidden` on both POST redrive paths; an ops token reaches the controller, i.e. neither 401 nor 403), see it fail, then add `"/api/command/admin/**"` to SPEC-0098's `SecurityConfig.ADMIN_PATHS` (the ops-only rule, which 0098 documents as "SPEC-0099 adds its redrive paths here") until green (AC-7)
  - files: oms-core/src/main/java/org/example/oms/config/SecurityConfig.java, oms-core/src/test/java/org/example/oms/integration/OperatorAccessIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.OperatorAccessIntegrationTest'` passes

- [x] **T-10** Record the approved P-06 exception in SPEC-0109's allowed list: add one `KAFKA_ALLOWED` entry, `org.example.oms.admin.CommandRedriveService`, with the reason "SPEC-0099: synchronous command redrive to the command topic through CommandRedriveSender (approved P-06 exception)", in the form the `KAFKA_ALLOWED` Javadoc prescribes; change nothing else in the rule (AC-4)
  - files: oms-core/src/test/java/org/example/oms/architecture/ArchitectureRules.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.architecture.KafkaOutboxArchitectureTest' --tests 'org.example.oms.architecture.CommandQuerySeparationArchitectureTest' --tests 'org.example.oms.architecture.LayeringArchitectureTest'` passes, and `grep -n "SPEC-0099" oms-core/src/test/java/org/example/oms/architecture/ArchitectureRules.java` shows exactly one allowed-list entry

### Behaviour: end to end (integration)

- [x] **T-11** Write `OutboxRedriveIntegrationTest` (extends `AbstractFillFlowIntegrationTest`; ops token from SPEC-0097's `TestJwtIssuer`): `#redriveReleasesParkedRowAndHeldRowsInOrder`, `#redriveOfPendingOrUnknownChangesNothing`, `#persistentCauseParksAgainAndKeepsHold`, as in the design's Test Strategy; fix what T-4 / T-8 wiring misses until green (AC-1, AC-2, AC-3)
  - files: oms-core/src/test/java/org/example/oms/integration/OutboxRedriveIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.OutboxRedriveIntegrationTest'` passes (3 tests)

- [x] **T-12** Write `CommandRedriveIntegrationTest` (extends `AbstractFillFlowIntegrationTest`): `#redrivenFillIsAppliedOnce`, `#secondRedriveIsRefusedAsDuplicate`, `#unknownOffsetIs404`, `#recordWithoutHeaderIs422AndNothingWritten` (DLT records written with the headers Spring's recoverer writes; end offsets of `commands` compared before and after each refusal), until green (AC-4, AC-5, AC-6)
  - files: oms-core/src/test/java/org/example/oms/integration/CommandRedriveIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.CommandRedriveIntegrationTest'` passes (4 tests)

- [x] **T-13** Add `QueryProfileIntegrationTest#redriveEndpointsDoNotExist` (query instance, valid ops token: both POST paths answer 404) and make it green (AC-8)
  - files: oms-core/src/test/java/org/example/oms/integration/QueryProfileIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.QueryProfileIntegrationTest'` passes

### Behaviour: oms-ui

- [x] **T-14** Write `OMSApiService.test.ts` › `posts the redrive endpoints` (outbox id path; DLT path with `encodeURIComponent(topic)`, partition and offset), see it fail, then add `OutboxRedriveResult` / `CommandRedriveResult` to `types.ts` and `redriveOutboxMessage` / `redriveDeadLetter` to `OMSApiService` on SPEC-0097's authenticated client until green (AC-9)
  - files: oms-ui/frontend/src/services/OMSApiService.ts, oms-ui/frontend/src/services/OMSApiService.test.ts, oms-ui/frontend/src/types/types.ts
  - verify: `cd oms-ui/frontend && npm test -- src/services/OMSApiService.test.ts` passes

- [x] **T-15** Write the `OutboxView.test.tsx` cases `redrives a stuck message after confirmation and reloads`, `shows the problem title and keeps the view on error`, `offers no redrive for pending or held messages` (Cancel calls nothing), see them fail, then add to `MessageDetail` the Redrive button (STUCK only), inline confirmation, disabled-while-running state, success status line with `heldBehind`, and `role="alert"` error with the problem `title` until green (AC-9)
  - files: oms-ui/frontend/src/components/OutboxView.tsx, oms-ui/frontend/src/components/OutboxView.scss, oms-ui/frontend/src/components/OutboxView.test.tsx
  - verify: `cd oms-ui/frontend && npm test -- src/components/OutboxView.test.tsx` passes

- [x] **T-16** Write the `DeadLetterView.test.tsx` cases `offers redrive only for commands.oms-core.DLT records` and `redrives with the record's partition and offset after confirmation`, see them fail, then add `REDRIVABLE_DLT` and the Redrive button with the same confirmation, success and error display to `RecordDetail` until green (AC-9)
  - files: oms-ui/frontend/src/components/DeadLetterView.tsx, oms-ui/frontend/src/components/DeadLetterView.scss, oms-ui/frontend/src/components/DeadLetterView.test.tsx
  - verify: `cd oms-ui/frontend && npm test -- src/components/DeadLetterView.test.tsx` passes, then the whole `cd oms-ui/frontend && npm test` passes

### Documentation

- [x] **T-17** Update the knowledge base as listed in the design's Knowledge Base Updates: event-publication (redrive procedure replaces the hand-written SQL reset; redrive the earliest row of a backfilled aggregate), FR-024, NFR-005, outbox-message (STUCK → PENDING, which columns are reset), command-api (the two Redrive operations, answers, problem types, `oms-ops`, absent on the query service), query-api (pointer from Admin), kafka-messaging (the P-06 exception via `CommandRedriveSender`, header `oms-redrive-of`), exception-handling (`not-parked` 409, `not-redrivable` 422), observability (`oms_admin_redrive_total{kind,outcome}`, the `[redrive]` line), ui/admin-ui §9 (buttons, confirmation, result and error display) (AC-1, AC-4, AC-7, AC-9)
  - files: oms-knowledge-base/capabilities/event-publication.md, oms-knowledge-base/capabilities/functional-requirements/FR-024-retry-failed-publication.md, oms-knowledge-base/capabilities/non-functional-requirements/NFR-005-dead-letter-failed-commands.md, oms-knowledge-base/domain/model/outbox-message.md, oms-knowledge-base/domain/interfaces/command-api.md, oms-knowledge-base/domain/interfaces/query-api.md, oms-knowledge-base/architecture/patterns/kafka-messaging.md, oms-knowledge-base/framework/exception-handling.md, oms-knowledge-base/infrastructure/observability.md, oms-knowledge-base/ui/admin-ui.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0, and `grep -n "follow-up ticket" oms-knowledge-base/ui/admin-ui.md oms-knowledge-base/capabilities/event-publication.md` no longer finds the read-only / manual-replay wording

### Verification

- [x] **T-18** Run spec verify (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-9)
  - verify: `node specs/tools/spec.mjs verify SPEC-0099` exits 0

## Notes

- **Order.** Implemented after SPEC-0097 and SPEC-0098 and before SPEC-0105 (batch order
  … 0097 → 0098 → 0099 → 0105 → 0100); 0107, 0106, 0108, 0109 and 0110 are done before T-1. Check
  the design's assumptions A1–A6 before T-3; where an earlier ticket used other names, use theirs.
- **Names taken from the earlier plans** (the design allows "0097's name if different"):
  principal helper SPEC-0097 `RestPrincipal.current()` (design: `CurrentPrincipal`); ops-only rule
  SPEC-0098 `SecurityConfig.ADMIN_PATHS` (T-9); role test SPEC-0098 `OperatorAccessIntegrationTest`
  (design's example: `AdminAuthorizationWebMvcTest`); test tokens SPEC-0097 `TestJwtIssuer`.
- **Contract version.** The design says `info.version` 3.7.0 → 3.8.0, but SPEC-0097 T-1 already
  bumps oms-cmd-api.yml to 3.8.0. T-1 bumps one minor above whatever 0097/0098 left (expected
  3.8.0 → 3.9.0).
- **P-06 exception (approved by the requester with the design).** The command redrive publishes
  directly through `MessagePublisher` (as `CommandRedriveSender`). T-10 records it in SPEC-0109's
  `KAFKA_ALLOWED` as one entry with a reason naming SPEC-0099, as 0109's plan prescribes. The
  service reaches Kafka through the interface, so the rule would pass without the entry; the entry
  makes the sanctioned path explicit. The rule's targets are not changed. `kafka-messaging.md`
  documents the exception (T-17).
- **oms-ui test command.** SPEC-0110 moves oms-ui to Vitest (`npm test`); one file runs with
  `npm test -- <path>`. If 0110 is not yet done, use `npm test -- --watchAll=false <path>`.
- **Added during implementation.** The Redrive button, its inline confirmation and the problem-title
  error are one small shared component, `oms-ui/frontend/src/components/RedriveAction.tsx`, used by both
  views (T-15, T-16) instead of two copies; its styles are in the shared `Operations.scss`. T-10 also
  adds `CommandRedriveSender` to the P-06 rule's targets with a fixture test, and `RedriveApi` to the
  P-09 rule (design: Changed during implementation). T-2 sets `useTags` for the command API generation
  and tags `/execute` (design: Changed during implementation).
- No task needs a human (no commit, approval or manual stack step). T-5, T-9, T-11, T-12 and T-13
  need Docker (Testcontainers).
