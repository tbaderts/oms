# Tasks — SPEC-0107: Extract the Kafka error policy into a library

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

- [x] **T-1** Scaffold the plain library build `oms-kafka-errors/` (settings.gradle and build.gradle exactly as design §1, Gradle wrapper copied from oms-contracts) and stage `gradlew` as executable with `git add oms-kafka-errors/gradlew && git update-index --chmod=+x oms-kafka-errors/gradlew` (staging only, no commit) (AC-1)
  - files: oms-kafka-errors/settings.gradle, oms-kafka-errors/build.gradle, oms-kafka-errors/gradlew, oms-kafka-errors/gradlew.bat, oms-kafka-errors/gradle/wrapper/gradle-wrapper.jar, oms-kafka-errors/gradle/wrapper/gradle-wrapper.properties
  - verify: `cd oms-kafka-errors && ./gradlew build` succeeds, `./gradlew tasks --all` lists no `bootJar`, and `git ls-files -s oms-kafka-errors/gradlew` shows mode `100755`
- [x] **T-2** Write the copy guard `NoServiceCopiesTest` first (design §4: `copiesIn(Path)` walks `<root>/*/src` except oms-kafka-errors and matches `<Five>.java` and `<Five>Test.java`; `aCopyIsReportedByPath` plants `oms-x/src/main/java/a/DeadLetters.java` in a `@TempDir`; `noServiceCarriesACopy` scans `..`). Make `aCopyIsReportedByPath` green; `noServiceCarriesACopy` stays red, naming today's service copies, until T-10 (AC-3, AC-2)
  - files: oms-kafka-errors/src/test/java/org/example/kafka/errors/NoServiceCopiesTest.java
  - verify: `cd oms-kafka-errors && ./gradlew test --tests 'org.example.kafka.errors.NoServiceCopiesTest.aCopyIsReportedByPath'` passes, and `--tests 'org.example.kafka.errors.NoServiceCopiesTest.noServiceCarriesACopy'` fails with paths such as `oms-core/src/main/java/org/example/oms/kafka/errors/DeadLetters.java` in its message
- [x] **T-3** Move the union of the three test copies into the library (design §3), package `org.example.kafka.errors`: `ErrorClassifierTest` (oms-core copy plus the streaming copy's `SerializationException` cases); `DeadLettersTest` (oms-core copy with service `"svc"`, plus `consumerFailureHeadersUseSpringsNamesAndTheRecordsOrigin` and `headerNamesAreSpringKafkas`, which asserts each `DeadLetters.DltHeaders` constant equals `KafkaHeaders.DLT_*`); `ErrorPolicyPropertiesTest` (`defaultsAndBinding`, `rejectsSettingsThatWouldBreakAConsumer`, `windowBackOffStopsOnceTheWaitsReachRetryFor`, and the new `startupFailsWhenMaxIntervalExceedsRetryFor` using `ApplicationContextRunner`, root-cause message `kafka.error-policy.max-interval must be <= retry-for`). Red until T-4 (AC-1, AC-5, AC-6)
  - files: oms-kafka-errors/src/test/java/org/example/kafka/errors/ErrorClassifierTest.java, oms-kafka-errors/src/test/java/org/example/kafka/errors/DeadLettersTest.java, oms-kafka-errors/src/test/java/org/example/kafka/errors/ErrorPolicyPropertiesTest.java
  - verify: `cd oms-kafka-errors && ./gradlew compileTestJava` fails only on the missing `org.example.kafka.errors` main classes (red)
- [x] **T-4** Move the five classes into `oms-kafka-errors/src/main/java/org/example/kafka/errors/` (design §2): `ErrorClassifier` (Javadoc names the single copy), `ErrorPolicyProperties`, `DeadLetterMetrics`, `DeadLetterTopicProvisioner` (package line only), and `DeadLetters` from the streaming variant with its nested header class made `public static final class DltHeaders` holding the eight `kafka_dlt-*` literals. Leave the service copies in place for now (AC-1, AC-5, AC-6)
  - files: oms-kafka-errors/src/main/java/org/example/kafka/errors/ErrorClassifier.java, oms-kafka-errors/src/main/java/org/example/kafka/errors/ErrorPolicyProperties.java, oms-kafka-errors/src/main/java/org/example/kafka/errors/DeadLetters.java, oms-kafka-errors/src/main/java/org/example/kafka/errors/DeadLetterMetrics.java, oms-kafka-errors/src/main/java/org/example/kafka/errors/DeadLetterTopicProvisioner.java
  - verify: `cd oms-kafka-errors && ./gradlew test --tests 'org.example.kafka.errors.ErrorClassifierTest' --tests 'org.example.kafka.errors.DeadLettersTest' --tests 'org.example.kafka.errors.ErrorPolicyPropertiesTest'` passes, and after `./gradlew jar`, `jar tf build/libs/oms-kafka-errors-0.0.1-SNAPSHOT.jar` lists `org/example/kafka/errors/*.class` and no `BOOT-INF/`
- [x] **T-5** Add the AC-7 guard `verifyNoSpringKafka` to oms-streaming-service's `build.gradle` (design §5, D-4) and make `check` depend on it, before the service consumes the library (AC-7)
  - files: oms-streaming-service/build.gradle
  - verify: `cd oms-streaming-service && ./gradlew verifyNoSpringKafka` passes, and `./gradlew dependencies --configuration runtimeClasspath` shows no `org.springframework.kafka`
- [x] **T-6** Switch oms-core to the library: `includeBuild('../oms-kafka-errors')` in its settings.gradle and `implementation 'org.example.oms:oms-kafka-errors'` in build.gradle. Write `kafka/errors/DeadLetterHeaderNamesTest#libraryHeaderNamesAreSpringKafkas` (each of the eight `DeadLetters.DltHeaders.X` equals `KafkaHeaders.X`) and `kafka/errors/ErrorPolicyYamlTest` (the `theServiceYamlNamesItselfAndUsesTheSharedDefaults` body). Repoint imports to `org.example.kafka.errors` in `ErrorPolicyConfig`, `KafkaConsumerConfig`, `KafkaProducerConfig`, `KafkaTopicsConfig`, `OutboxDeadLetterPublisher`, `OutboxRelay`, `OutboxRelayTest`, the integration tests (imports only) and every other grep hit. Delete the five main classes and the three moved tests (AC-2, AC-4, AC-5, AC-6)
  - files: oms-core/settings.gradle, oms-core/build.gradle, oms-core/src/main/java/org/example/oms/kafka/errors/*.java, oms-core/src/main/java/org/example/oms/config/KafkaConsumerConfig.java, oms-core/src/main/java/org/example/oms/config/KafkaProducerConfig.java, oms-core/src/main/java/org/example/oms/config/KafkaTopicsConfig.java, oms-core/src/main/java/org/example/oms/service/OutboxDeadLetterPublisher.java, oms-core/src/main/java/org/example/oms/service/OutboxRelay.java, oms-core/src/test/java/org/example/oms/kafka/errors/*.java, oms-core/src/test/java/org/example/oms/integration/*.java, oms-core/src/test/java/org/example/oms/service/OutboxRelayTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.kafka.errors.DeadLetterHeaderNamesTest' --tests 'org.example.oms.kafka.errors.ErrorPolicyYamlTest' --tests 'org.example.oms.kafka.errors.KafkaClientCoverageTest' --tests 'org.example.oms.service.OutboxRelayTest'` passes, and `grep -rnE "oms\.kafka\.errors\.(ErrorClassifier|ErrorPolicyProperties|DeadLetters|DeadLetterMetrics|DeadLetterTopicProvisioner)" oms-core/src` finds nothing
- [x] **T-7** Run oms-core's error-policy integration tests against the library and confirm their diff is import lines only (AC-4, AC-5)
  - files: (none; check only)
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.CommandErrorPolicyIntegrationTest' --tests 'org.example.oms.integration.CommandDeadLetterIntegrationTest' --tests 'org.example.oms.integration.DeadLetterTopicsIntegrationTest' --tests 'org.example.oms.integration.OutboxDeadLetterIntegrationTest' --tests 'org.example.oms.integration.DeadLetterReaderIntegrationTest'` passes, and `git diff -U0 oms-core/src/test/java/org/example/oms/integration` changes only `import` lines
- [x] **T-8** Switch oms-streaming-service to the library: includeBuild and dependency; add `kafka/errors/ErrorPolicyYamlTest`; repoint imports in `ErrorPolicyConfig`, `RecordErrorPolicy`, `StreamingDeadLetterPublisher`, `StreamErrorPolicyIntegrationTest` and `KafkaEventStreamProviderTest` (fully qualified name); delete the five main classes and the three moved tests (AC-2, AC-4, AC-6, AC-7)
  - files: oms-streaming-service/settings.gradle, oms-streaming-service/build.gradle, oms-streaming-service/src/main/java/org/example/streaming/kafka/errors/*.java, oms-streaming-service/src/test/java/org/example/streaming/kafka/errors/*.java, oms-streaming-service/src/test/java/org/example/streaming/kafka/StreamErrorPolicyIntegrationTest.java, oms-streaming-service/src/test/java/org/example/streaming/service/KafkaEventStreamProviderTest.java
  - verify: `cd oms-streaming-service && ./gradlew verifyNoSpringKafka test --tests 'org.example.streaming.kafka.errors.ErrorPolicyYamlTest' --tests 'org.example.streaming.kafka.StreamErrorPolicyIntegrationTest' --tests 'org.example.streaming.kafka.errors.KafkaClientCoverageTest' --tests 'org.example.streaming.service.KafkaEventStreamProviderTest'` passes
- [x] **T-9** Switch oms-exchange-simulator to the library: includeBuild and dependency; add `kafka/errors/ErrorPolicyYamlTest`; repoint imports in `KafkaErrorHandlingConfig`, `DeadLetterProducer`, `CommandDeadLetterPublisher`, `CommandGatewayTest` and `OrderListenerErrorPolicyIntegrationTest`; delete the five main classes and the three moved tests (AC-2, AC-4, AC-6)
  - files: oms-exchange-simulator/settings.gradle, oms-exchange-simulator/build.gradle, oms-exchange-simulator/src/main/java/org/example/simulator/kafka/errors/*.java, oms-exchange-simulator/src/main/java/org/example/simulator/kafka/CommandDeadLetterPublisher.java, oms-exchange-simulator/src/test/java/org/example/simulator/kafka/errors/*.java, oms-exchange-simulator/src/test/java/org/example/simulator/kafka/CommandGatewayTest.java, oms-exchange-simulator/src/test/java/org/example/simulator/kafka/OrderListenerErrorPolicyIntegrationTest.java
  - verify: `cd oms-exchange-simulator && ./gradlew test --tests 'org.example.simulator.kafka.errors.ErrorPolicyYamlTest' --tests 'org.example.simulator.kafka.OrderListenerErrorPolicyIntegrationTest' --tests 'org.example.simulator.kafka.CommandGatewayTest' --tests 'org.example.simulator.kafka.errors.KafkaClientCoverageTest'` passes
- [x] **T-10** Turn the copy guard green: the library's full `check` passes with no service copies left (AC-1, AC-2, AC-3)
  - files: (none; check only)
  - verify: `cd oms-kafka-errors && ./gradlew check` passes (including `NoServiceCopiesTest.noServiceCarriesACopy`), and `grep -rln "import org.example.kafka.errors" oms-core/src/main oms-streaming-service/src/main oms-exchange-simulator/src/main` lists at least one file per service
- [x] **T-11** Wire the module into the root composite: `includeBuild('oms-kafka-errors')` after oms-contracts in root `settings.gradle`; add `'oms-kafka-errors'` to `includedBuildNames` and subtract it from `bootJarBuildNames` in root `build.gradle` (design §6) (AC-1, AC-4)
  - files: settings.gradle, build.gradle
  - verify: `./gradlew buildAll` from the repository root succeeds and its output includes `:oms-kafka-errors:` tasks
- [x] **T-12** Register the module for the spec workflow and CI: add `oms-kafka-errors` to `specs/config.json` `modules` (`verify: ["./gradlew check"]`, `impacts` the three services); add `- { module: oms-kafka-errors, tasks: "assemble check" }` after oms-contracts in the gradle matrix of `.github/workflows/build.yml`; then run `node specs/tools/spec.mjs set SPEC-0107 modules oms-kafka-errors,oms-core,oms-streaming-service,oms-exchange-simulator` (AC-1, AC-3)
  - files: specs/config.json, .github/workflows/build.yml
  - verify: `cd specs/tools && node --test` passes (including `ci-workflow.test.mjs`), and `node specs/tools/spec.mjs status SPEC-0107` lists the four modules
- [x] **T-13** Update the knowledge base and project docs (design "Knowledge Base Updates"): the Error policy section and `resource:` links of `kafka-messaging.md` (one library, `NoServiceCopiesTest`, `DeadLetters.DltHeaders`; drop "The copies are kept identical"); the `CLAUDE.md` module list and structure tree; the `specs/project.md` module list. Do not hand-edit `openwiki/`
  - files: oms-knowledge-base/architecture/patterns/kafka-messaging.md, CLAUDE.md, specs/project.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0, and `grep -rnE "(oms|streaming|simulator)/kafka/errors/(ErrorClassifier|DeadLetters|ErrorPolicyProperties|DeadLetterMetrics|DeadLetterTopicProvisioner)\.java" oms-knowledge-base CLAUDE.md specs/project.md` finds nothing
- [x] **T-14** Run spec verify (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7)
  - files: (none)
  - verify: `node specs/tools/spec.mjs verify SPEC-0107` exits 0 (runs `./gradlew check` in oms-kafka-errors, oms-core including integrationTest, oms-streaming-service including `verifyNoSpringKafka`, and oms-exchange-simulator)

## Notes

- Implementation order (batch brief): this ticket is first in the oms-core lane (0107 → 0106 → …), so it is planned against today's code and assumes no other ticket.
- T-2 leaves `noServiceCarriesACopy` red on purpose until T-10, so T-3 to T-9 must not use the library's full `check` as their verify.
- T-1 only stages the executable bit (`git update-index`). Committing stays with the requester after review (CLAUDE.md); no task commits.
- T-12 changes ticket metadata only through `node specs/tools/spec.mjs set`, never by editing ticket.md.
- Docker: no change. The service Dockerfiles copy the boot jar, which embeds the library jar.
- T-11 (2026-12-05): `./gradlew buildAll --continue` ran the `:oms-kafka-errors:` tasks and passed every included build except `:oms-ui:test` (EOFException). That failure belongs to SPEC-0110's Vite migration, which was in progress in oms-ui at the same time in the shared tree, not to this ticket.
