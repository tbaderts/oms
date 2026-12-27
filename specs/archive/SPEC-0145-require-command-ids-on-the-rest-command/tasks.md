# Tasks — SPEC-0145: Require command ids on the REST command API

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

- [x] **T-1** Write `LifecycleCommandsContractTest#everyCommandButTheCreateRequiresACommandId` failing (for each type in the discriminator mapping, `required` contains `commandId`, except `OrderCreateCmd`). Then add `commandId` to `required` in the 14 command schemas of `oms-cmd-api.yml`, extend the description of `commandId` on `Command` and the description of the `409` response as in the design, mark the change BREAKING in the contract's change notes if it has any, and regenerate. Pass the id in every caller of the 14 generated constructors that no longer compiles (AC-8)
  - files: oms-contracts/src/main/openapi/oms-cmd-api.yml, oms-contracts/src/test/java/org/example/common/contracts/LifecycleCommandsContractTest.java
  - verify: `cd oms-contracts && ./gradlew clean build` passes, and `cd oms-core && ./gradlew compileJava compileTestJava` passes
- [x] **T-2** Write `CommandControllerWebMvcTest#aCommandWithoutCommandIdIsRefused` (parameterised over the 14 types, also for a blank id: `400`, `OMS-VAL-002`, `errors` has the key `commandId`, the dispatcher is not called), `#aCreateWithoutCommandIdIsDispatched` and `CommandIdRequiredContractTest#theValidatorAgreesWithTheContract` (reads the contract from the oms-contracts jar) failing. Then add `CommandIdRequiredValidator` in `org.example.oms.api` and register it in `CommandController` with the `@InitBinder` of the design (AC-1, AC-2, AC-8)
  - files: oms-core/src/main/java/org/example/oms/api/CommandIdRequiredValidator.java, oms-core/src/main/java/org/example/oms/api/CommandController.java, oms-core/src/test/java/org/example/oms/api/CommandControllerWebMvcTest.java, oms-core/src/test/java/org/example/oms/api/CommandIdRequiredContractTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.api.CommandControllerWebMvcTest' --tests 'org.example.oms.api.CommandIdRequiredContractTest'` passes
- [x] **T-3** Write `GlobalExceptionHandlerTest#aRepeatedFillIsADuplicateCommandProblem` (create the class unless an earlier ticket has) and `CommandIdRequiredIntegrationTest#aRepeatedFillAnswers409` failing. Then make the controller's first refusal case `refused.isRepeat()`, give `DuplicateCommandException` an optional detail (the fill's reason when `alreadyApplied`), and make `GlobalExceptionHandler` use it as the problem's detail and leave `commandId` out of the properties when it is null. Check that the existing `CommandListenerTest` case for a repeated fill still passes (AC-5)
  - files: oms-core/src/main/java/org/example/oms/api/CommandController.java, oms-core/src/main/java/org/example/oms/api/GlobalExceptionHandler.java, oms-core/src/main/java/org/example/oms/service/DuplicateCommandException.java, oms-core/src/test/java/org/example/oms/api/GlobalExceptionHandlerTest.java, oms-core/src/test/java/org/example/oms/integration/CommandIdRequiredIntegrationTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.api.*' --tests 'org.example.oms.config.CommandListenerTest'` and `./gradlew integrationTest --tests 'org.example.oms.integration.CommandIdRequiredIntegrationTest'` pass
- [x] **T-4** Write `CommandIdRequiredIntegrationTest#aCommandWithoutCorrelationIdGetsTheRootOrderId` (a create and a fill: the event's and the outbox row's `correlation_id` equal the root order id, read with the relay paused), `#aSentCorrelationIdIsKept` and `#aCreateAsTheClientsSendItIsApplied` (the body mission control's load generator sends) failing. Then add `correlationIdOf(command, order)` to `OrderEventAppender` and use it in the three places that read the command's correlation id (AC-6, AC-7, AC-10)
  - files: oms-core/src/main/java/org/example/oms/service/OrderEventAppender.java, oms-core/src/test/java/org/example/oms/integration/CommandIdRequiredIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.CommandIdRequiredIntegrationTest'` passes
- [x] **T-5** Add `CommandIdRequiredIntegrationTest#aRefusedCancelRequestChangesNothing`, `#aResentCreateAnswersAsBefore`, `#aCancelRequestRepeatedAfterACancelRejectIsADuplicate` and `#twoIdenticalCommandsAtOnceApplyOnce` (two threads: one `200`, one `409`, one event with that `command_id`). They should pass on the code of T-2 and T-3; fix what they find (AC-1, AC-2, AC-3, AC-4)
  - files: oms-core/src/test/java/org/example/oms/integration/CommandIdRequiredIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.CommandIdRequiredIntegrationTest'` passes
- [x] **T-6** Write `RequestTemplatesTest#everyTemplateCommandButACreateHasACommandId` failing (oms-core, reads `../tools/api-templates/*.http` and `rest.http`: every JSON body with a `type` other than `OrderCreateCmd` has a `commandId`). Then add `"commandId": "{{$guid}}"` to the accept and the fill in `tools/api-templates/lifecycle.http` and to the fill in `oms-core/rest.http`, and to any other body the test finds (AC-9)
  - files: tools/api-templates/lifecycle.http, oms-core/rest.http, oms-core/src/test/java/org/example/oms/api/RequestTemplatesTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.api.RequestTemplatesTest'` passes
- [x] **T-7** Update the knowledge base: `domain/interfaces/command-api.md` (`commandId` required except on a create, marked as a breaking change of this ticket; the `409` for a repeated fill and what a client's retry does with `duplicate-command`; the default correlation id), the idempotency sections of `architecture/patterns/kafka-messaging.md` and `transaction-handling.md` (REST commands are deduplicated by `commandId` like Kafka commands), `domain/model/order-event.md` (`correlation_id` is always set for new events), `architecture-review-2026-12-16.md` and `log.md` (R-6 closed) (AC-8)
  - files: oms-knowledge-base/domain/interfaces/command-api.md, oms-knowledge-base/architecture/patterns/kafka-messaging.md, oms-knowledge-base/architecture/patterns/transaction-handling.md, oms-knowledge-base/domain/model/order-event.md, oms-knowledge-base/architecture/assessments/architecture-review-2026-12-16.md, oms-knowledge-base/log.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0
- [x] **T-8** Run spec verify (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-9, AC-10)
  - files: none
  - verify: `node specs/tools/spec.mjs verify SPEC-0145` exits 0

## Notes

- The design declares an exception to policy P-04: the breaking change is not versioned. The
  maintainer approved the design with it; `verification.md` repeats the exception.
- T-1 uses `clean build` in oms-contracts so the generated constructors are fresh. The other
  services that consume the command models (oms-exchange-simulator) are compiled by the verify run
  through the module's impacts; a caller of a changed constructor there is fixed in T-1.
- SPEC-0141, SPEC-0146 and SPEC-0150 change `CommandController` too. The ticket is implemented in
  the oms-core lane, one ticket at a time.
- **Generated constructors drop the id.** The required-args constructor the generator writes for the
  14 types takes `commandId` as its last argument and ignores it (it passes only `type` to `Command`).
  T-1 therefore changed the 75 test callers to the setters (`new X().type(…).commandId(…)`), not to the
  new constructor. No production code calls these constructors. `OrderLifecycleCommandProcessorTest`
  found it: the deduplication cases failed with the id passed that way.
- Existing REST tests that sent a command without a `commandId` now send one. One expectation changed on
  purpose: `VenueFactRefusalIntegrationTest#restRefusalIsAnsweredAndNotDeadLettered` expected `400` for
  a repeated fill and now expects the `409` of AC-5.
- T-6: the request templates are declared as inputs of oms-core's `test` task in `build.gradle`, so an
  edit to a template re-runs `RequestTemplatesTest`.
- T-7: `architecture-review-2026-12-16.md` is a point-in-time record and is not rewritten
  (`semantic-layer/knowledge-base-strategy.md`). R-6 is closed in `log.md`, as earlier findings were.
  Also updated because they described the old answer: `FR-010`, `FR-017`, `execution-processing.md`,
  `exception-handling.md` and `outbox-message.md`.
- **A caller the proposal missed.** `LoadSuiteRunnerTest#close` (opt-in, `OMS_LOAD_SUITE=true`) posts an
  `OrderCloseCmd` per order and sent no `commandId`; the independent review found it. It now sends
  `load-close-<orderId>`. The verify run compiles it but does not run it.
- Also from the review: the `400` description in the contract, the generated-constructor trap in
  `contract-first-codegen.md`, and stale sentences in `logging-and-tracing.md`, `order-lifecycle.md`,
  `execution-processing.md` and `OrderTaskContext`.
- **T-8, first full verify (2026-12-25): failed** on one test this ticket did not cause,
  `OtlpExportIntegrationTest` in oms-streaming-service. It sent one record right after start-up to a
  consumer that starts at the latest offset, so under load the record could be missed. It now sends until
  the record is read, as its sibling tests do. T-8 had been ticked before the result was read; the ticket
  was reopened.
- **T-8, second full verify: failed** because the Docker VM ran out of memory (the OMS stack was running
  next to the tests) and a Kafka test container could not start. With the stack stopped, the third run passed.
