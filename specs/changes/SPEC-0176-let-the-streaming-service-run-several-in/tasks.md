# Tasks — SPEC-0176: Let the streaming service run several instances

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

- [x] **T-1** Keep the next offset of each partition in the process (AC-5)
  - files: oms-streaming-service/src/main/java/org/example/streaming/kafka/LivePositions.java, oms-streaming-service/src/test/java/org/example/streaming/kafka/LivePositionsTest.java
  - verify: `./gradlew test` in oms-streaming-service with `--tests` for `*LivePositionsTest` passes; the new tests failed before the change
- [x] **T-2** Give every start a consumer group of its own, remove `CONSUMER_GROUP`, and start from the kept positions (AC-1, AC-2, AC-3, AC-5)
  - files: oms-streaming-service/src/main/java/org/example/streaming/config/KafkaConfig.java, oms-streaming-service/src/main/java/org/example/streaming/service/KafkaEventStreamProvider.java, oms-streaming-service/src/main/resources/application.yml, docker-compose.yml, oms-streaming-service/src/test/java/org/example/streaming/config/KafkaConfigTest.java
  - verify: `./gradlew test` in oms-streaming-service with `--tests` for `*KafkaConfigTest`, `*KafkaEventStreamProviderTest` passes; the new tests failed before the change
- [x] **T-3** Refuse a subscription before the instance reads the topics (AC-4)
  - files: oms-streaming-service/src/main/java/org/example/streaming/service/NotReadingYetException.java, oms-streaming-service/src/main/java/org/example/streaming/service/KafkaEventStreamProvider.java, oms-streaming-service/src/main/java/org/example/streaming/controller/TradeBlotterController.java, oms-streaming-service/src/test/java/org/example/streaming/service/KafkaEventStreamProviderTest.java
  - verify: `./gradlew test` in oms-streaming-service with `--tests` for `*KafkaEventStreamProviderTest` passes; the new tests failed before the change
- [x] **T-4** Report not ready until the instance reads (AC-4)
  - files: oms-streaming-service/src/main/java/org/example/streaming/kafka/KafkaReadingHealthIndicator.java, oms-streaming-service/src/main/resources/application.yml, oms-streaming-service/src/test/java/org/example/streaming/kafka/KafkaReadingHealthIndicatorTest.java
  - verify: `./gradlew test` in oms-streaming-service with `--tests` for `*KafkaReadingHealthIndicatorTest` passes; the new tests failed before the change
- [x] **T-5** Prove two instances against one Kafka: every event to both, coming and going, no past event, readiness, the first snapshot, a lost consumer, a bad record (AC-1, AC-2, AC-3, AC-4, AC-5, AC-7)
  - files: oms-streaming-service/src/test/java/org/example/streaming/kafka/TwoInstancesIntegrationTest.java
  - verify: the streaming service's single-test command for `TwoInstancesIntegrationTest` passes
- [x] **T-6** Let the existing Kafka tests wait for the readiness (AC-4)
  - files: oms-streaming-service/src/test/java/org/example/streaming/kafka/EntitledStreamIntegrationTest.java, oms-streaming-service/src/test/java/org/example/streaming/kafka/StreamErrorPolicyIntegrationTest.java
  - verify: `EntitledStreamIntegrationTest` and `StreamErrorPolicyIntegrationTest` pass
- [x] **T-7** Leave stopped streaming groups out of the lag alert and the panels, and report when nobody reads (AC-6)
  - files: oms-core/grafana/provisioning/alerting/oms-rules.yml, oms-core/grafana/dashboards/oms-infrastructure.json, oms-core/grafana/dashboards/oms-overview.json, oms-core/src/test/resources/alerting/rule-tests.yml, oms-core/src/test/java/org/example/oms/integration/AlertRulesProvisioningTest.java
  - verify: `./gradlew integrationTest` in oms-core with `--tests` for `AlertRuleEvaluationTest`, `AlertRulesProvisioningTest` passes; the new tests failed before the change
- [x] **T-8** Update the knowledge base and the README of the streaming service
  - files: oms-knowledge-base/architecture/context/streaming-service.md, oms-knowledge-base/architecture/patterns/kafka-messaging.md, oms-knowledge-base/infrastructure/observability.md, oms-streaming-service/README.md, oms-knowledge-base/log.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base`, `npm --prefix tools/okf-check test`, `node tools/okf-check/check-kb-refs.mjs` and `node tools/docs-check/docs-check.mjs --root .` exit 0
- [x] **T-9** Run the policy check
  - files: none
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

- T-7 and T-8 were finished together: `AlertRulesProvisioningTest` wants a runbook section for every rule, which T-8 writes.
- T-6 also takes the unused `group-id` out of `OtlpExportIntegrationTest`.
- CLAUDE.md, named in the design's Knowledge Base Updates, has no list of alerts any more (`824f9de`), so nothing changes there.
