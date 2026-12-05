# Design — SPEC-0107: Extract the Kafka error policy into a library

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

SPEC-0077's error policy exists three times, one copy per service, in a `kafka.errors` package:

| Class | oms-core `org.example.oms.kafka.errors` | oms-streaming-service `org.example.streaming.kafka.errors` | oms-exchange-simulator `org.example.simulator.kafka.errors` |
|---|---|---|---|
| `ErrorClassifier` (116 lines) | identical except a Javadoc line naming "the copies" | same | same |
| `ErrorPolicyProperties` (88) | identical | identical | identical |
| `DeadLetterMetrics` (43) | identical | identical | identical |
| `DeadLetterTopicProvisioner` (189) | identical | identical | identical |
| `DeadLetters` (108 / 133 / 108) | uses Spring's `org.springframework.kafka.support.KafkaHeaders` | **diverged**: own package-private nested `KafkaHeaders` with the eight `kafka_dlt-*` literals, plus `addConsumerFailure(...)` | same as oms-core |

Per-service wiring that stays (proposal "What Changes"):

- oms-core: `kafka/errors/ErrorPolicyConfig` (`@EnableConfigurationProperties(ErrorPolicyProperties.class)`,
  `DeadLetters` and `DeadLetterMetrics` beans), `kafka/errors/DeadLetterSender`,
  `config/KafkaConsumerConfig` (Spring Kafka `DefaultErrorHandler`, `ErrorClassifier.isRetryable`),
  `config/KafkaProducerConfig`, `config/KafkaTopicsConfig` (provisioner bean),
  `service/OutboxDeadLetterPublisher`, `service/OutboxRelay`, `admin/DeadLetterReader` (reads with
  Spring's `KafkaHeaders.DLT_*`).
- oms-streaming-service: `kafka/errors/ErrorPolicyConfig`, `RecordErrorPolicy`,
  `StreamingDeadLetterPublisher` (reactor-kafka, no Spring Kafka at runtime).
- oms-exchange-simulator: `kafka/errors/KafkaErrorHandlingConfig`, `DeadLetterProducer`,
  `kafka/CommandDeadLetterPublisher`.

Unit tests, also copied: `DeadLettersTest`, `ErrorClassifierTest`, `ErrorPolicyPropertiesTest` in each
module's `src/test/java/.../kafka/errors/`, plus the per-service `KafkaClientCoverageTest` (stays). The
copies of the tests differ:

- oms-core's `ErrorClassifierTest` uses Spring Kafka's `DeserializationException` and
  `ListenerExecutionFailedException`; the streaming copy substitutes Kafka's `SerializationException`
  and a `RuntimeException`.
- streaming's `DeadLettersTest` adds `consumerFailureHeadersUseSpringsNamesAndTheRecordsOrigin` and
  `headerNamesAreSpringKafkas`.
- `ErrorPolicyPropertiesTest#theServiceYamlNamesItselfAndUsesTheSharedDefaults` reads the
  **service's own** `/application.yml` and asserts its `service-name`; that method is service-specific.

**Closest existing example:** `oms-contracts`, a plain `java-library` build with the Spring Boot BOM
through `io.spring.dependency-management`, `group = 'org.example.oms'`, included by each service's
`settings.gradle` (`includeBuild('../oms-contracts')`) and consumed as
`implementation 'org.example.oms:oms-contracts'`. Its `verifyContracts` task is the model for the
copy guard; `KafkaClientCoverageTest#aNewClientIsReported` is the model for testing a source-tree scan.

Read: `oms-knowledge-base/architecture/patterns/kafka-messaging.md` (Error policy section),
`specs/policies/architecture-policies.md`, `specs/project.md`, root `settings.gradle` / `build.gradle`,
`specs/config.json`, `.github/workflows/build.yml`, the service Dockerfiles (they copy the built
boot jar, so they need no change).

**Implementation order.** This ticket goes first in the oms-core lane (brief: 0107 → 0106 → …), so it
is designed against today's code and assumes no other ticket. SPEC-0099 (redrive) and SPEC-0100
(alerts) build on the single copy; neither changes what this ticket moves.

## Approach

### 1. New library build `oms-kafka-errors/` (repository root, next to oms-contracts)

```
oms-kafka-errors/
├── settings.gradle            rootProject.name = 'oms-kafka-errors'
├── build.gradle               java-library, no Spring Boot plugin
├── gradlew, gradlew.bat, gradle/wrapper/*   copied from oms-contracts (gradlew committed executable:
│                                            git update-index --chmod=+x, cf. SPEC-0096)
└── src/
    ├── main/java/org/example/kafka/errors/
    │   ErrorClassifier.java  ErrorPolicyProperties.java  DeadLetters.java
    │   DeadLetterMetrics.java  DeadLetterTopicProvisioner.java
    └── test/java/org/example/kafka/errors/
        ErrorClassifierTest.java  ErrorPolicyPropertiesTest.java  DeadLettersTest.java
        NoServiceCopiesTest.java   (the AC-3 guard)
```

`build.gradle`:

```groovy
/*
 * oms-kafka-errors — the Kafka error policy (SPEC-0077), once, for every service (SPEC-0107).
 * A plain library like oms-contracts: no bootJar, included by each service's settings.gradle.
 * It must not depend on Spring Kafka at runtime: oms-streaming-service has none (reactor-kafka).
 */
plugins {
    id 'java-library'
    id 'io.spring.dependency-management' version '1.1.7'
}

group = 'org.example.oms'
version = '0.0.1-SNAPSHOT'

java { toolchain { languageVersion = JavaLanguageVersion.of(25) } }

configurations { compileOnly { extendsFrom annotationProcessor } }

repositories { mavenCentral() }

dependencyManagement {
    imports { mavenBom "org.springframework.boot:spring-boot-dependencies:4.1.0" }
}

dependencies {
    // On the public surface (Headers, Admin config, MeterRegistry, @ConfigurationProperties, BackOff).
    api 'org.apache.kafka:kafka-clients'
    api 'io.micrometer:micrometer-core'
    api 'org.springframework.boot:spring-boot'      // brings spring-core (BackOff) and spring-context
    implementation 'org.slf4j:slf4j-api'
    compileOnly 'org.projectlombok:lombok'
    annotationProcessor 'org.projectlombok:lombok'

    testImplementation 'org.springframework.boot:spring-boot-starter-test'
    // Test only: ErrorClassifierTest pins Spring Kafka's own exceptions. Never main/api (AC-7).
    testImplementation 'org.springframework.kafka:spring-kafka'
    testRuntimeOnly 'org.junit.platform:junit-platform-launcher'
}

tasks.named('test') { useJUnitPlatform() }
```

Versions come from the same Boot BOM the services use, so the library resolves to the versions the
services already run.

### 2. The five classes, moved

Each moves to package `org.example.kafka.errors` with its code unchanged, except:

- **`ErrorClassifier`**: the Javadoc line "keep the copies … in step" becomes "the single copy, in
  oms-kafka-errors (SPEC-0107)". Classification table unchanged.
- **`DeadLetters`**: the streaming variant is the base (it already avoids Spring Kafka and has
  `addConsumerFailure`). Its nested header-name class becomes public and is renamed so it cannot be
  confused with Spring's class of the same simple name in services that import both:

  ```java
  /** Spring Kafka's dead-letter header names, spelled out: the library has no Spring Kafka (AC-7).
   *  Pinned against KafkaHeaders.DLT_* by oms-core's DeadLetterHeaderNamesTest. */
  public static final class DltHeaders {
      public static final String DLT_EXCEPTION_FQCN = "kafka_dlt-exception-fqcn";
      public static final String DLT_EXCEPTION_CAUSE_FQCN = "kafka_dlt-exception-cause-fqcn";
      public static final String DLT_EXCEPTION_MESSAGE = "kafka_dlt-exception-message";
      public static final String DLT_EXCEPTION_STACKTRACE = "kafka_dlt-exception-stacktrace";
      public static final String DLT_ORIGINAL_TOPIC = "kafka_dlt-original-topic";
      public static final String DLT_ORIGINAL_PARTITION = "kafka_dlt-original-partition";
      public static final String DLT_ORIGINAL_OFFSET = "kafka_dlt-original-offset";
      public static final String DLT_ORIGINAL_TIMESTAMP = "kafka_dlt-original-timestamp";
      private DltHeaders() {}
  }
  ```

  The literals equal Spring's constants, so the headers oms-core and the simulator write on the
  producer side (`addFailure`) are byte-for-byte what they write today. Consumer-side headers in
  oms-core and the simulator are still written by Spring's `DeadLetterPublishingRecoverer` (wiring,
  unchanged).
- **`ErrorPolicyProperties`, `DeadLetterMetrics`, `DeadLetterTopicProvisioner`**: package line only.
  Package-private members (`MAX_POLL_INTERVAL`, `DEFAULT_REQUEST_TIMEOUT`, `MAX_STACKTRACE`,
  `MAX_FRAMES`, `stackTrace`, `STARTUP_WAIT_MS`) stay package-private; only the moved tests use them,
  and they move into the same package. No wiring class uses them (checked by grep).

### 3. The moved unit tests (union of the copies)

- `ErrorClassifierTest`: oms-core's copy (Spring Kafka exceptions; spring-kafka is a test dependency)
  plus the streaming copy's `SerializationException` cases as extra assertions, so neither copy's
  coverage is lost.
- `DeadLettersTest`: oms-core's copy, service name `"svc"`, plus the streaming copy's
  `consumerFailureHeadersUseSpringsNamesAndTheRecordsOrigin` and a
  `headerNamesAreSpringKafkas` that asserts each `DltHeaders` constant equals
  `org.springframework.kafka.support.KafkaHeaders.DLT_*` (available at test scope).
- `ErrorPolicyPropertiesTest`: `defaultsAndBinding`, `rejectsSettingsThatWouldBreakAConsumer`,
  `windowBackOffStopsOnceTheWaitsReachRetryFor` as today, plus a new
  `startupFailsWhenMaxIntervalExceedsRetryFor` (AC-6): an `ApplicationContextRunner` with a test
  `@Configuration @EnableConfigurationProperties(ErrorPolicyProperties.class)` and
  `kafka.error-policy.service-name=svc, retry-for=PT10S, max-interval=PT30S` asserts the context fails
  and its root cause message is `kafka.error-policy.max-interval must be <= retry-for`.
- `theServiceYamlNamesItselfAndUsesTheSharedDefaults` does **not** move (it reads the service's
  yaml). It stays in each service as `kafka/errors/ErrorPolicyYamlTest` (same body, service name
  unchanged), so the guard's names (`ErrorPolicyPropertiesTest`) are not reused in services.

### 4. Copy guard (AC-3): `NoServiceCopiesTest` in the library

A JUnit test, like `KafkaClientCoverageTest`, rather than a Gradle task (decision D-3):

```java
class NoServiceCopiesTest {
    static final List<String> NAMES = List.of("ErrorClassifier", "ErrorPolicyProperties",
            "DeadLetters", "DeadLetterMetrics", "DeadLetterTopicProvisioner");

    /** Files under <module>/src of every sibling module other than this library that are named
     *  after one of NAMES, or after NAMES + "Test" (the moved unit tests). Paths relative to root. */
    static List<String> copiesIn(Path repoRoot) { … walk repoRoot/*/src, skip oms-kafka-errors,
            match file name in {N.java, NTest.java} … }

    @Test void noServiceCarriesACopy() {
        assertThat(copiesIn(Path.of("..")))
            .as("The Kafka error policy lives only in oms-kafka-errors (SPEC-0107). Delete these copies "
                + "and import org.example.kafka.errors instead").isEmpty();
    }

    @Test void aCopyIsReportedByPath(@TempDir Path root) { // plant oms-x/src/main/java/a/DeadLetters.java
        assertThat(copiesIn(root)).containsExactly("oms-x/src/main/java/a/DeadLetters.java");
    }
}
```

The test's working directory is the library's project dir (Gradle default), so `..` is the repo root.
Scanning every `../*/src` (not a fixed list) also covers modules added later (oms-price-service today).
AssertJ prints the offending paths in the failure message, which "names the offending file".

### 5. Switching the services

For each of oms-core, oms-streaming-service, oms-exchange-simulator:

- `settings.gradle`: add `includeBuild('../oms-kafka-errors')` after the oms-contracts line, with the
  same comment style (keeps `cd <service> && ./gradlew …` standalone).
- `build.gradle`: add `implementation 'org.example.oms:oms-kafka-errors'` next to oms-contracts, with a
  comment `// The Kafka error policy (SPEC-0077), one copy for every service (SPEC-0107).`
- Delete `src/main/java/.../kafka/errors/{ErrorClassifier,ErrorPolicyProperties,DeadLetters,DeadLetterMetrics,DeadLetterTopicProvisioner}.java`
  and `src/test/java/.../kafka/errors/{ErrorClassifierTest,ErrorPolicyPropertiesTest,DeadLettersTest}.java`.
- Add `src/test/java/.../kafka/errors/ErrorPolicyYamlTest.java` (the yaml method, see §3).
- Replace imports `org.example.{oms,streaming,simulator}.kafka.errors.<Five>` with
  `org.example.kafka.errors.<Five>`, and add explicit imports to the wiring classes that sat in the
  same package (they used the five without imports). Files:
  - oms-core main: `kafka/errors/ErrorPolicyConfig`, `config/KafkaConsumerConfig`,
    `config/KafkaProducerConfig`, `config/KafkaTopicsConfig`, `service/OutboxDeadLetterPublisher`,
    `service/OutboxRelay`. Tests: `integration/CommandErrorPolicyIntegrationTest`,
    `integration/DeadLetterTopicsIntegrationTest`, `integration/OutboxDeadLetterIntegrationTest`,
    `service/OutboxRelayTest`, and any other hit of `grep -rn "oms.kafka.errors\.\(ErrorClassifier\|ErrorPolicyProperties\|DeadLetters\|DeadLetterMetrics\|DeadLetterTopicProvisioner\)"`.
  - streaming main: `kafka/errors/ErrorPolicyConfig`, `RecordErrorPolicy`,
    `StreamingDeadLetterPublisher`. Tests: `kafka/StreamErrorPolicyIntegrationTest`,
    `service/KafkaEventStreamProviderTest` (fully qualified `ErrorPolicyProperties`).
  - simulator main: `kafka/errors/KafkaErrorHandlingConfig`, `kafka/errors/DeadLetterProducer`,
    `kafka/CommandDeadLetterPublisher`. Tests: `kafka/CommandGatewayTest`,
    `kafka/OrderListenerErrorPolicyIntegrationTest`.
  - Only import lines change in the integration tests; no assertion changes (AC-4).
- oms-core gets `src/test/java/org/example/oms/kafka/errors/DeadLetterHeaderNamesTest.java` (AC-5):
  for each of the eight constants, `DeadLetters.DltHeaders.X` equals `KafkaHeaders.X`
  (`org.springframework.kafka.support.KafkaHeaders`), i.e. what `admin/DeadLetterReader` reads.
- `KafkaClientCoverageTest` in each service is unchanged (its proof files are wiring classes that stay).
- oms-streaming-service `build.gradle` gets the AC-7 guard (decision D-4):

  ```groovy
  // SPEC-0107 AC-7: this service has no Spring Kafka at runtime; oms-kafka-errors must not bring it.
  tasks.register('verifyNoSpringKafka') {
      group = 'verification'
      description = 'Fails if org.springframework.kafka is on the runtime classpath.'
      def runtime = configurations.runtimeClasspath
      doLast {
          def hits = runtime.incoming.resolutionResult.allComponents
              .collect { it.moduleVersion }
              .findAll { it != null && it.group == 'org.springframework.kafka' }
          if (hits) {
              throw new GradleException("Spring Kafka on the runtime classpath: $hits")
          }
      }
  }
  tasks.named('check') { dependsOn 'verifyNoSpringKafka' }
  ```

### 6. Root composite, spec config and CI (plan tasks of this ticket, per the batch brief)

- Root `settings.gradle`: `includeBuild('oms-kafka-errors')` after `includeBuild('oms-contracts')`,
  with the same comment ("included by each service's own settings.gradle; listed here for the
  aggregate tasks").
- Root `build.gradle`: add `'oms-kafka-errors'` to `includedBuildNames`; `bootJarBuildNames =
  includedBuildNames - 'oms-contracts' - 'oms-kafka-errors'` (comment: both are plain libraries).
- `specs/config.json` → `modules`:
  ```json
  "oms-kafka-errors": {
    "verify": ["./gradlew check"],
    "impacts": ["oms-core", "oms-streaming-service", "oms-exchange-simulator"]
  }
  ```
  and then `node specs/tools/spec.mjs set SPEC-0107 modules oms-kafka-errors,oms-core,oms-streaming-service,oms-exchange-simulator`.
- `.github/workflows/build.yml` gradle matrix: `- { module: oms-kafka-errors, tasks: "assemble check" }`
  after oms-contracts (`specs/tools/ci-workflow.test.mjs` requires a job per config.json module; run
  `cd specs/tools && node --test` to confirm).
- Docker: no change. The service Dockerfiles copy the already built boot jar, which contains the
  library jar under `BOOT-INF/lib`.

```mermaid
flowchart LR
  L[oms-kafka-errors<br/>org.example.kafka.errors] --> C[oms-core<br/>ErrorPolicyConfig, KafkaConsumerConfig,<br/>OutboxRelay, OutboxDeadLetterPublisher]
  L --> S[oms-streaming-service<br/>ErrorPolicyConfig, RecordErrorPolicy,<br/>StreamingDeadLetterPublisher]
  L --> X[oms-exchange-simulator<br/>KafkaErrorHandlingConfig, DeadLetterProducer,<br/>CommandDeadLetterPublisher]
  K[oms-contracts] --> C & S & X
```

### Mapping to the proposal's What Changes

| Proposal bullet | Where |
|---|---|
| New library with the single copy and its tests | §1–§3 |
| Services depend via `includeBuild`, delete copies and tests | §5 |
| Build check against reintroduced classes | §4 (`NoServiceCopiesTest`, runs in the library's `check`) |
| Per-service wiring stays | §5 (imports only) |
| No runtime behaviour change | §2 (code unchanged, literals equal Spring's), AC-4/AC-5 tests |

## Contract Changes

None — no OpenAPI or Avro file changes. The behavioural "contract" of the policy is unchanged:
`kafka.error-policy.*` keys and defaults, `<topic>.<service>.DLT` names, `kafka_dlt-*`, `dlt-source`,
`dlt-service` header names and encodings, source-partition choice, and the metrics
`kafka.dead.letters{service,topic,side,exception}` / `kafka.dead.letters.failed{service,topic}`.
The only Java API change is the package (`org.example.kafka.errors`) and the public
`DeadLetters.DltHeaders` constants, both internal to this repository.

## Data & Persistence

None — no entity, table or Liquibase change.

## Events & Messaging

None — no new events, topics or outbox messages. Dead-letter topics, partitions, headers and payloads
are unchanged (AC-5). Consumer idempotency is unaffected: the retry/dead-letter decision is made by the
same `ErrorClassifier` code.

## Domain, State & Orchestration

None — no state machine, pipeline or validation change. The only "validation" involved is
`ErrorPolicyProperties`' compact-constructor checks, moved verbatim (same messages, AC-6).

## Alternatives & Decisions

- **D-1 (main) — A separate plain library build `oms-kafka-errors`, included with `includeBuild`.**
  - Rejected: putting the classes into **oms-contracts**. It is deliberately a contracts-only library
    with "no Spring dependencies beyond what generated code needs"; adding Kafka clients, Micrometer
    and Spring Boot configuration binding would put them on oms-ui's and oms-price-service's
    classpaths (they include oms-contracts) and mix two reasons to change in one module.
  - Rejected: a Gradle subproject in a multi-project build. The repository is a composite of
    standalone builds (P-18); a subproject would break `cd <service> && ./gradlew check`.
  - Rejected: keeping copies plus a byte-compare check. It enforces sameness but still needs every
    change made three times, which is the finding (M-1).
  - Rejected: a Spring Boot auto-configuration/starter (out of scope in the proposal).
- **D-2 — `DeadLetters` declares the `kafka_dlt-*` names itself (`DeadLetters.DltHeaders`), pinned
  against Spring's `KafkaHeaders` by a test in oms-core and in the library's test scope.**
  Rejected: depending on spring-kafka from the library (breaks AC-7; reactor-kafka service would get
  Spring Kafka at runtime). Renamed from the streaming copy's `KafkaHeaders` to avoid a simple-name
  clash with Spring's class in oms-core and the simulator.
- **D-3 — The copy guard is a JUnit test (`NoServiceCopiesTest`) in the library, not a Gradle task
  like `verifyContracts`.** A test can prove itself with a planted file in a `@TempDir` (AC-3 then has
  an automated test, P-14) and follows `KafkaClientCoverageTest`. It runs in the library's `check`
  via `test`. Rejected: a `verifyCopies` Gradle task — equally effective but untestable without a
  Gradle TestKit setup.
- **D-4 — AC-7 is guarded by a `verifyNoSpringKafka` task in oms-streaming-service's `check`.**
  It checks exactly the classpath the AC names. Rejected: a one-off manual `./gradlew dependencies`
  run (not repeatable); a check in the library only (proves the library, not the service).
- **D-5 — Library dependencies are `api` for types on its public surface** (`kafka-clients`,
  `micrometer-core`, `spring-boot`), `implementation` for slf4j, compile-only Lombok, all versioned by
  the Spring Boot 4.1.0 BOM. Every consumer already has these artifacts, so no new dependency enters
  any service (P-17); spring-kafka and spring-boot-starter-test are test-only in the library.
- **D-6 — The services' yaml test stays per service as `ErrorPolicyYamlTest`.** It reads the service's
  own `application.yml`; renaming keeps the guard's `ErrorPolicyPropertiesTest` name free of service
  copies.
- Changed during implementation: the library's `test` task gets `outputs.upToDateWhen { false }` and `outputs.cacheIf { false }`, because
  `NoServiceCopiesTest` reads the sibling modules' `src` trees, which are not inputs of the library build;
  without it Gradle could skip the tests as up to date and miss a newly added service copy (AC-3).
- Changed during implementation: the library adds `testImplementation 'org.apache.avro:avro:1.12.1'` (the
  version oms-contracts uses), because the moved `ErrorClassifierTest` constructs `AvroRuntimeException`.
  Test scope only; the classifier still matches Avro by class name.
- Build changes recorded here (P-17, rule R10): new `oms-kafka-errors/{settings,build}.gradle`;
  root `settings.gradle` and `build.gradle`; `settings.gradle` and `build.gradle` of the three
  services; `specs/config.json`; `.github/workflows/build.yml`.

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| A header literal differs from Spring's, so `DeadLetterReader` / SPEC-0099 redrive cannot read producer-side dead letters. | `DeadLetterHeaderNamesTest` (oms-core) and `DeadLettersTest#headerNamesAreSpringKafkas` (library) pin all eight; `OutboxDeadLetterIntegrationTest` reads real records. |
| The library drags Spring Kafka into oms-streaming-service. | spring-kafka only at test scope in the library; `verifyNoSpringKafka` in streaming's `check`. |
| Version skew between library and services (different kafka-clients/micrometer). | Same Boot 4.1.0 BOM; with `includeBuild` Gradle resolves one version per artifact on each service's classpath. |
| Coverage lost when merging three test copies. | Union of the copies (§3); the streaming-only cases are kept. |
| `../*/src` scan in `NoServiceCopiesTest` hits large trees (e.g. `oms-ui`). | Only `<module>/src` is walked, never `node_modules` or `build`; file-name match only, no reads. |
| Logger name of `DeadLetterTopicProvisioner` changes package. | No logging config references `kafka.errors` (grep of yml/xml/properties); Loki queries use `service_name`, not logger. |
| `gradlew` committed without the executable bit (CI fails, as in SPEC-0096). | Plan task: `git update-index --chmod=+x oms-kafka-errors/gradlew`; the CI job for the module catches it. |
| Peer tickets edit the same service files in parallel. | This ticket goes first in the oms-core lane; it changes only imports in shared files. |

## Test Strategy

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit + build | oms-kafka-errors `ErrorClassifierTest` (all), `ErrorPolicyPropertiesTest` (all), `DeadLettersTest` (all); build check: `cd oms-kafka-errors && ./gradlew check` then `jar tf build/libs/oms-kafka-errors-0.0.1-SNAPSHOT.jar` has no `BOOT-INF/` | The moved classification, properties-validation and header tests run and pass in the library; the output is a plain jar (no Boot plugin, no `bootJar` task). |
| AC-2 | unit | oms-kafka-errors `NoServiceCopiesTest#noServiceCarriesACopy`; plus review grep `grep -rln "import org.example.kafka.errors" oms-{core,streaming-service,exchange-simulator}/src/main` | No file named after the five classes (or their tests) exists under any service's `src`; each service's main code imports them from `org.example.kafka.errors`. |
| AC-3 | unit | oms-kafka-errors `NoServiceCopiesTest#aCopyIsReportedByPath` (planted `oms-x/src/main/java/a/DeadLetters.java` in a `@TempDir` is returned by path) and `#noServiceCarriesACopy` (fails `check` with the path in the message) | Adding such a file to a service fails the library's `check` and names the file. |
| AC-4 | integration | `cd oms-core && ./gradlew check` incl. `CommandErrorPolicyIntegrationTest`, `CommandDeadLetterIntegrationTest`, `DeadLetterTopicsIntegrationTest`, `OutboxDeadLetterIntegrationTest`; `cd oms-streaming-service && ./gradlew check` incl. `StreamErrorPolicyIntegrationTest`; `cd oms-exchange-simulator && ./gradlew check` incl. `OrderListenerErrorPolicyIntegrationTest` | Each service compiles against the library through `includeBuild` and passes; the integration tests change only import lines (diff shows no assertion change). |
| AC-5 | integration + unit | The AC-4 integration tests (DLT topic `<topic>.<service>.DLT`, source partition, `kafka_dlt-*`/`dlt-*` headers, `kafka.dead.letters` +1); oms-core `DeadLetterHeaderNamesTest#libraryHeaderNamesAreSpringKafkas` (new); library `DeadLettersTest#headerNamesAreSpringKafkas` | Dead-letter output and metric are as before; the library's eight header names equal Spring Kafka's `KafkaHeaders.DLT_*`, which `DeadLetterReader` reads. |
| AC-6 | unit | library `ErrorPolicyPropertiesTest#startupFailsWhenMaxIntervalExceedsRetryFor` (new, `ApplicationContextRunner`), `#rejectsSettingsThatWouldBreakAConsumer`, `#defaultsAndBinding`; per service `ErrorPolicyYamlTest#theServiceYamlNamesItselfAndUsesTheSharedDefaults` (moved method) | `kafka.error-policy.*` binds with the same keys and defaults from each service's yaml; a context with `max-interval` > `retry-for` fails startup with `kafka.error-policy.max-interval must be <= retry-for`. The AC-4 integration tests boot each service with its real `application.yml`. |
| AC-7 | build | oms-streaming-service `verifyNoSpringKafka` task (part of `check`); manual cross-check `./gradlew dependencies --configuration runtimeClasspath` shows no `org.springframework.kafka` | The library adds no Spring Kafka to the streaming service's runtime classpath. |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No OpenAPI/Avro change; the new library holds Java code, not contracts. |
| P-02 | Specification before code, generated models only | n/a | No API or message change. |
| P-03 | Never edit generated code | comply | Nothing under `build/generated*` is touched. |
| P-04 | Contracts evolve compatibly | n/a | No contract change; DLT headers, topics and metrics unchanged (AC-5). |
| P-05 | Every state change is recorded in the event log | n/a | No order state change. |
| P-06 | Kafka only through the transactional outbox | comply | No new Kafka client; the outbox relay and dead-letter wiring stay as they are (`KafkaClientCoverageTest` unchanged and passing). |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change. |
| P-08 | Concurrency and idempotency are explicit | n/a | Classification and retry code moved verbatim; no change to redelivery or idempotency. |
| P-09 | Commands and queries stay separate | n/a | Not touched. |
| P-10 | State transitions go through the state machine and task pipeline | n/a | Not touched. |
| P-11 | Layering and conventions | comply | Follows the oms-contracts library pattern; package `org.example.kafka.errors` matches `org.example.<module>.<layer>` for a cross-service library (as `org.example.common.*` for contracts); constructor injection and bean wiring stay in the services. |
| P-12 | Jackson 3 only | n/a | No JSON binding in the moved classes. |
| P-13 | Errors and validation follow the framework specs | comply | No API errors involved; the properties validation keeps its messages; no exception is swallowed (provisioner logs failures as today). |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC has an automated test or build check (Test Strategy); `NoServiceCopiesTest`, `DeadLetterHeaderNamesTest`, `startupFailsWhenMaxIntervalExceedsRetryFor` and `verifyNoSpringKafka` are written before the copies are deleted. |
| P-15 | Observability | comply | Metric names and tags unchanged (`kafka.dead.letters*`); SLF4J logging in the provisioner unchanged. |
| P-16 | Security | n/a | No secrets, inputs or entitlements involved. |
| P-17 | Simplicity and dependencies | comply | No new third-party dependency in any service; the new build and every build edit are recorded in Alternatives & Decisions (D-1, D-4, D-5). Net code shrinks by about two copies. |
| P-18 | Modules build standalone | comply | Each service `includeBuild('../oms-kafka-errors')` in its own `settings.gradle`; the library builds alone; `specs/config.json` gets the module with `impacts` on its three consumers, so `spec verify` runs them. |
| P-19 | Documentation follows behaviour | comply | `kafka-messaging.md` updated (one library, not copies); see Knowledge Base Updates. |

## Knowledge Base Updates

- `oms-knowledge-base/architecture/patterns/kafka-messaging.md`: "Error policy" section says the five
  classes live once in the `oms-kafka-errors` library (`org.example.kafka.errors`), consumed by each
  service via `includeBuild`, guarded by `NoServiceCopiesTest`; remove "The copies are kept identical";
  repoint the `resource:` front-matter links from `oms-core/.../oms/kafka/errors/<Five>.java` to
  `oms-kafka-errors/src/main/java/org/example/kafka/errors/<Five>.java`; mention `DeadLetters.DltHeaders`
  as the header names a service without Spring Kafka uses. Check with
  `node tools/okf-check/okf-check.mjs oms-knowledge-base`.
- `architecture/context/streaming-service.md` and `exchange-simulator.md`: checked, they do not name
  the package; no change.
- Outside the KB (same ticket): `CLAUDE.md` module list and project-structure tree (add
  `oms-kafka-errors`, and note in "Code Generation"/structure that it is a shared plain library like
  oms-contracts); `specs/project.md` module list.
- OpenWiki pages (`openwiki/`) are generated; they are refreshed by an OpenWiki update run, not
  hand-edited.
