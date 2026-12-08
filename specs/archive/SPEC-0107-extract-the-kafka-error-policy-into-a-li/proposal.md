# Proposal — SPEC-0107: Extract the Kafka error policy into a library

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

SPEC-0077 gave every Kafka client in every service one error policy: classify the failure, retry
what may succeed for `kafka.error-policy.retry-for`, dead-letter the rest to
`<source topic>.<service-name>.DLT`. The policy is implemented three times. oms-core
(`org.example.oms.kafka.errors`), oms-streaming-service (`org.example.streaming.kafka.errors`) and
oms-exchange-simulator (`org.example.simulator.kafka.errors`) each carry their own copy of
`ErrorClassifier`, `ErrorPolicyProperties`, `DeadLetters`, `DeadLetterMetrics` and
`DeadLetterTopicProvisioner` (about 540 lines each), plus copies of the same four unit test classes.
`architecture/patterns/kafka-messaging.md` admits it: "The copies are kept identical, with the same
unit tests", and the `ErrorClassifier` Javadoc asks the reader to "keep the copies … in step".

Nothing enforces that. The copies have already started to diverge: oms-streaming-service has no
Spring Kafka at runtime, so its `DeadLetters` spells out Spring Kafka's `kafka_dlt-*` header names
as its own constants and carries extra methods. A change to the classification rules (which
exception is retryable), the retry window validation or the dead-letter header layout must be made
three times; forgetting one means two services dead-letter a record the third retries forever, or
write dead letters that the oms-core `DeadLetterReader` (and SPEC-0099's redrive) cannot read. That
is the review finding M-1 (review 2026-12-04, ticket 13).

oms-contracts already shows how to share code across this composite build without a published
artifact: a plain library each service pulls in with `includeBuild`. Doing nothing leaves the drift
risk in place, and every sibling ticket that touches dead letters (0099 redrive, 0100 alerts) has to
reason about three copies.

## What Changes

- A new plain library build (working name `oms-kafka-errors`, package `org.example.kafka.errors`)
  holds the single copy of `ErrorClassifier`, `ErrorPolicyProperties`, `DeadLetters`,
  `DeadLetterMetrics` and `DeadLetterTopicProvisioner`, and their unit tests.
- oms-core, oms-streaming-service and oms-exchange-simulator depend on it the way they depend on
  oms-contracts (`includeBuild` in their own `settings.gradle`, so each still builds standalone) and
  delete their copies of those five classes and of their unit tests.
- A build check (like oms-contracts' `verifyContracts`) fails when a service module reintroduces one
  of the five classes.
- Per-service wiring stays in each service: oms-core `ErrorPolicyConfig`, `DeadLetterSender`,
  `CommandBackOffs`, `OutboxDeadLetterPublisher`; oms-streaming-service `ErrorPolicyConfig`,
  `RecordErrorPolicy`, `StreamingDeadLetterPublisher`; oms-exchange-simulator
  `KafkaErrorHandlingConfig`, `DeadLetterProducer`; and every module's `KafkaClientCoverageTest`.
- No runtime behaviour changes. Configuration keys (`kafka.error-policy.*`), dead-letter topic
  names, `kafka_dlt-*` header names and values, partition choice, and the metric names and tags
  (`kafka.dead.letters`, `kafka.dead.letters.failed` with `service`, `topic`, `side`, `exception`)
  are unchanged. Nothing is **BREAKING** for any consumer.

## Scope

### In scope

- The new library build, with its own `./gradlew check` running the moved unit tests.
- Switching the three services to it and deleting their copies.
- The guard against copies reappearing.
- Wiring the library into the root composite (`settings.gradle`, aggregate `buildAll`/`checkAll`/
  `cleanAll`) so root builds include it.
- Updating the knowledge base page `architecture/patterns/kafka-messaging.md` (no more copies) and
  CLAUDE.md's module list.

### Out of scope

- Moving the per-service Spring Kafka / reactor-kafka wiring (error handlers, back-off for
  concurrency failures from SPEC-0048, dead-letter senders). The wiring differs per client type and
  stays where it is.
- Changing the policy itself: classification rules, retry window defaults, DLT naming, headers or
  metrics.
- A Spring Boot auto-configuration or starter for the library. Each service keeps registering the
  beans itself.
- Publishing the library to a Maven repository.
- oms-price-service: it has no Kafka client today.
- The command switches in `CommandListener`/`CommandDispatcher`; that is SPEC-0106.
- Architecture tests in general (P-06/P-09/P-10/P-11) and the Jackson 3 port of `JsonHelper`; that
  is SPEC-0109.
- Redriving dead letters (SPEC-0099) and alerting on the dead-letter metrics (SPEC-0100).

## Acceptance Criteria

- **AC-1** — Given the library build on its own, when `./gradlew check` runs in it, then the moved
  classification, properties-validation and dead-letter-header unit tests run there and pass, and
  the build output is a plain jar (no Spring Boot fat jar).
- **AC-2** — Given the repository after the change, when the source trees of oms-core,
  oms-streaming-service and oms-exchange-simulator are searched, then none of them contains a class
  named `ErrorClassifier`, `ErrorPolicyProperties`, `DeadLetters`, `DeadLetterMetrics` or
  `DeadLetterTopicProvisioner`, and each service's main code imports them from
  `org.example.kafka.errors`.
- **AC-3** — Given a service module into which a file named after one of those five classes is
  added, when `./gradlew check` runs in the library build, then it fails and names the offending
  file.
- **AC-4** — Given each of the three services on its own, when `cd <service> && ./gradlew check`
  runs, then it compiles against the library through `includeBuild` and passes, including the
  existing error-policy integration tests (`CommandErrorPolicyIntegrationTest`,
  `CommandDeadLetterIntegrationTest`, `DeadLetterTopicsIntegrationTest`,
  `OutboxDeadLetterIntegrationTest` in oms-core, `StreamErrorPolicyIntegrationTest` in
  oms-streaming-service, `OrderListenerErrorPolicyIntegrationTest` in oms-exchange-simulator) with no
  change to their assertions.
- **AC-5** — Given a record that fails with a non-retryable error in any of the three services, when
  it is processed, then it is written to `<source topic>.<service-name>.DLT` on the source
  partition with the same `kafka_dlt-*` header names and values as before, and
  `kafka.dead.letters{service,topic,side,exception}` increases by 1 (proven by the integration tests
  of AC-4, and by a test in oms-core asserting that the library's header names equal Spring Kafka's
  `KafkaHeaders.DLT_*`, which `DeadLetterReader` reads).
- **AC-6** — Given a service's existing `application.yml`, when it starts, then
  `kafka.error-policy.*` binds as before, and a configuration with `max-interval` greater than
  `retry-for` still fails startup with the same validation message.
- **AC-7** — Given oms-streaming-service, when its runtime classpath is listed
  (`./gradlew dependencies --configuration runtimeClasspath`), then it contains no
  `org.springframework.kafka` artifact, i.e. the library does not drag Spring Kafka into a service
  that has none today.

## Impact

| Area | Impact |
|---|---|
| Modules | New library build `oms-kafka-errors` (needs a `modules` entry in `specs/config.json` with `verify: ["./gradlew check"]` and `impacts: [oms-core, oms-streaming-service, oms-exchange-simulator]`; not added by this proposal). Changed: oms-core, oms-streaming-service, oms-exchange-simulator; root `settings.gradle` and `build.gradle` aggregate tasks. |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none: same DLT topics, partitions, headers and payloads |
| Consumers (oms-ui, downstream) | none. Metric names and tags unchanged, so dashboards and SPEC-0100 alerts are unaffected. Docker images unchanged (they copy the built jar). |
| Knowledge base | `architecture/patterns/kafka-messaging.md` (error policy section: one library, not copies; its `resource:` link), `architecture/context/streaming-service.md` and `exchange-simulator.md` where they name the package, CLAUDE.md and `specs/project.md` module lists. |

## Open Questions

- [resolved] Name and package of the library? → assumption: `oms-kafka-errors`, package
  `org.example.kafka.errors`, group `org.example.oms`, next to oms-contracts at the repository root.
  Cheap to rename before design.
- [resolved] A separate library, or put the classes into oms-contracts? → assumption: a separate
  library. oms-contracts is deliberately "not a Spring Boot module … no Spring dependencies beyond
  what generated code needs"; these classes need Kafka clients, Micrometer and Spring Boot
  configuration properties.
- [resolved] Which classes move? → assumption: only the five that are copies today. The wiring
  classes differ per service (Spring Kafka `DefaultErrorHandler` vs reactor-kafka) and stay.
- [resolved] How does the library get Spring Kafka's `kafka_dlt-*` header names without depending
  on Spring Kafka (AC-7)? → assumption: it declares them as its own constants, as oms-streaming-service
  does today, with a unit test in a service that has Spring Kafka asserting they equal
  `KafkaHeaders.DLT_*`.
- [resolved] Does the library need a `specs/config.json` module entry? → yes; flagged for the
  maintainer, since agents do not edit config.json. Until it exists, `spec verify` covers the
  library only through the three services' builds.
- [resolved] Order relative to siblings → this ticket goes first in the planned order; SPEC-0106
  (command registry) and SPEC-0099 (redrive, which reads `kafka_dlt-*` headers) build on the single
  copy. SPEC-0109's architecture tests can rely on AC-3's guard instead of adding their own.
