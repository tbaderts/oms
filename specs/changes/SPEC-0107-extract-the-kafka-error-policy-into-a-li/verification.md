# Verification — SPEC-0107: Extract the Kafka error policy into a library

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Library `check` runs the moved tests; output is a plain jar | oms-kafka-errors `ErrorClassifierTest` (3 tests), `DeadLettersTest` (7), `ErrorPolicyPropertiesTest` (4), `NoServiceCopiesTest` (2), all passed (evidence/oms-kafka-errors-1.log, `oms-kafka-errors/build/test-results/test`). The build applies only `java-library`, with no Boot plugin and no `bootJar` task. `jar tf build/libs/oms-kafka-errors-0.0.1-SNAPSHOT.jar` lists only `org/example/kafka/errors/*.class`, no `BOOT-INF/` (T-4). | PASS |
| AC-2 | No service holds the five classes; services import `org.example.kafka.errors` | `NoServiceCopiesTest#noServiceCarriesACopy` scans every `../*/src` and passed. `grep -rln "import org.example.kafka.errors"` finds 6 main files in oms-core, 3 in oms-streaming-service and 3 in oms-exchange-simulator (T-10). | PASS |
| AC-3 | A copy added to a service fails the library `check` and names the file | `NoServiceCopiesTest#aCopyIsReportedByPath` plants `oms-x/src/main/java/a/DeadLetters.java` in a `@TempDir` and gets exactly that path back. Manual check during T-10: planting `oms-core/src/main/java/tmpguard/DeadLetters.java` made `./gradlew check` fail, and the report named `oms-core/src/main/java/tmpguard/DeadLetters.java`; removing it made `check` pass again. The test task is never up to date and never cached, so the scan always runs. | PASS |
| AC-4 | Each service's standalone `check` passes, error-policy integration tests unchanged | `spec verify` ran `./gradlew check` in each module standalone, exit 0 (evidence/oms-core-1.log, oms-streaming-service-1.log, oms-exchange-simulator-1.log). Passing: oms-core `CommandErrorPolicyIntegrationTest` (5), `CommandDeadLetterIntegrationTest` (1), `DeadLetterTopicsIntegrationTest` (2), `OutboxDeadLetterIntegrationTest` (5), `DeadLetterReaderIntegrationTest` (4); streaming `StreamErrorPolicyIntegrationTest` (7); simulator `OrderListenerErrorPolicyIntegrationTest` (5). `git diff` of these tests changes import lines only. | PASS |
| AC-5 | Same DLT topic, partition, `kafka_dlt-*` headers and `kafka.dead.letters` +1 | The AC-4 integration tests assert the DLT topic, the source partition, the headers and the counter. oms-core `DeadLetterHeaderNamesTest#libraryHeaderNamesAreSpringKafkas` and library `DeadLettersTest#headerNamesAreSpringKafkas` pin all eight `DeadLetters.DltHeaders` constants to Spring's `KafkaHeaders.DLT_*`. | PASS |
| AC-6 | `kafka.error-policy.*` binds as before; `max-interval > retry-for` fails startup with the same message | Library `ErrorPolicyPropertiesTest#startupFailsWhenMaxIntervalExceedsRetryFor` (`ApplicationContextRunner`, root cause `kafka.error-policy.max-interval must be <= retry-for`), `#defaultsAndBinding` and `#rejectsSettingsThatWouldBreakAConsumer`. `ErrorPolicyYamlTest#theServiceYamlNamesItselfAndUsesTheSharedDefaults` in all three services. The services' integration tests boot with their real `application.yml`. | PASS |
| AC-7 | No `org.springframework.kafka` on streaming's runtime classpath | `verifyNoSpringKafka` is part of streaming's `check` and ran in evidence/oms-streaming-service-1.log. `./gradlew dependencies --configuration runtimeClasspath` shows 0 `org.springframework.kafka` lines (T-5). A negative check during T-5 added a temporary `runtimeOnly spring-kafka`, which failed the task with `Spring Kafka on the runtime classpath: [org.springframework.kafka:spring-kafka:4.1.0]`; the edit was then reverted. | PASS |

## Goal Assessment

The goal was to make the retry and dead-letter rules exist once instead of three times, consumed
like oms-contracts (M-1). The goal is met:

- The five classes and their unit tests now exist only in `oms-kafka-errors`.
- The three services consume the library through `includeBuild` and keep only their wiring.
- The library is in the root composite, `specs/config.json` (with `impacts` on all three services)
  and CI.
- A guard fails the library's `check` if a same-named copy reappears.

Known limit, by design: the guard matches file names. A renamed re-implementation would not be
caught. The service template and `kafka-messaging.md` now tell authors to use the library.
`openwiki/` is generated and still describes the old copies until the next OpenWiki update run.

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No OpenAPI or Avro change; the library holds Java code only. |
| P-02 | Specification before code, generated models only | N/A | No API or message change. |
| P-03 | Never edit generated code | PASS | Nothing under `build/generated*` touched. |
| P-04 | Contracts evolve compatibly | N/A | No contract change. Topic names, headers and metrics are unchanged (AC-5). |
| P-05 | Every state change is recorded in the event log | N/A | No order state change. |
| P-06 | Kafka only through the transactional outbox | PASS | No new Kafka client. Each service's `KafkaClientCoverageTest` is unchanged and passes. |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change. |
| P-08 | Concurrency and idempotency are explicit | N/A | Classification and retry code moved verbatim; the reviewer diffed each file against all three HEAD copies. |
| P-09 | Commands and queries stay separate | N/A | Not touched. |
| P-10 | State transitions go through the state machine and task pipeline | N/A | Not touched. |
| P-11 | Layering and conventions | PASS | Follows the oms-contracts library pattern. Package is `org.example.kafka.errors`. Bean wiring stays in the services. |
| P-12 | Jackson 3 only | N/A | No JSON in the moved classes. |
| P-13 | Errors and validation follow the framework specs | PASS | Properties validation messages are unchanged (AC-6 test). No exception is newly swallowed. |
| P-14 | Test first, every AC proven by an automated test | PASS | `NoServiceCopiesTest` and the moved tests were written red before the code (T-2, T-3). Every AC has an automated test or build check (table above). |
| P-15 | Observability | PASS | Metric names and tags are unchanged and are asserted by `DeadLettersTest#countsByServiceTopicSideAndRootCause` and the integration tests. |
| P-16 | Security | N/A | No inputs, secrets or entitlements. |
| P-17 | Simplicity and dependencies | PASS | Every R10 build-change warning for this ticket's files is recorded in design.md D-1 to D-6 and in "Changed during implementation". The two test-only additions are Avro and the uncached test task. The `oms-ui/*` R10 warnings belong to SPEC-0110. No new third-party dependency in any service. |
| P-18 | Modules build standalone | PASS | Each service `includeBuild('../oms-kafka-errors')` in its own `settings.gradle`. `spec verify` ran each of the four modules standalone. |
| P-19 | Documentation follows behaviour | PASS | `kafka-messaging.md`, `service-template.md` and `delivery/ci-cd.md` updated; so were `CLAUDE.md` and `specs/project.md`. okf-check reports 0 errors. |

## Independent Review

spec-reviewer verdict: MET, all seven ACs PROVEN, no blocking or major finding. Its minor findings:

1. **`delivery/ci-cd.md` did not list oms-kafka-errors.** Fixed: added to the CI job table and the
   verify table.
2. **`service-template.md` did not tell a new Kafka service to use the library.** Fixed: the Kafka
   row now names the `includeBuild` and the dependency.
3. **The library test task could be restored from a build cache and skip the scan.** Fixed: added
   `outputs.cacheIf { false }` and recorded it in design.md. `spec verify` was re-run afterwards.
4. **`verification.md` was still the template.** Resolved: this document.
5. **`build.yml` and `specs/config.json` mix SPEC-0107 and SPEC-0110 hunks.** Not a code defect. It
   is noted for the commit, so that each ticket's hunks are committed separately.

## Automated Evidence

There were two `spec verify` runs:

- **07:15.** All four modules ran in full, exit 0:
  - oms-kafka-errors `check`: 8 s.
  - oms-core `check` with integrationTest: 874 s.
  - oms-streaming-service `check`, including `verifyNoSpringKafka`: 79 s.
  - oms-exchange-simulator `check`: 122 s.
- **2026-12-05T07:32:43Z.** This is the final run in `evidence/last-run.json`: result `pass`,
  fingerprint `3f66b0dd89093f8f`, scope "changes since main (merge-base 87158aec)". It followed the
  review fixes.
  - oms-kafka-errors `check`: exit 0. Its `test` task re-ran: it is never up to date.
  - oms-core, oms-streaming-service and oms-exchange-simulator `check`: exit 0, and up to date. The
    library jar did not change (only the test-task configuration did), so their inputs were the
    ones that passed in full at 07:15.
- **Policy check.** PASS, with 0 errors. The R10/P-17 warnings are recorded in design.md, except the
  `oms-ui/*` ones, which belong to SPEC-0110.

## Follow-ups

- The next OpenWiki update run should refresh the generated pages that still describe three copies
  (`openwiki/` is not hand-edited).
- Commit SPEC-0107's hunks in `.github/workflows/build.yml` and `specs/config.json` separately from
  SPEC-0110's hunks in the same files.

## Verdict

Verdict: GOAL MET
