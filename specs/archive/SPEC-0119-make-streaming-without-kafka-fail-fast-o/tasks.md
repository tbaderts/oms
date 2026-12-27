# Tasks — SPEC-0119: Make streaming without Kafka fail fast or work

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

- [x] **T-1** Write TradeBlotterControllerKafkaRequiredTest red (empty ObjectProvider → IllegalStateException with NO_PROVIDER; a provider is used as is), then switch the constructor to ObjectProvider with NO_PROVIDER (AC-1, AC-3)
  - files: oms-streaming-service/src/test/java/org/example/streaming/controller/TradeBlotterControllerKafkaRequiredTest.java, oms-streaming-service/src/main/java/org/example/streaming/controller/TradeBlotterController.java
  - verify: `./gradlew test --tests '*TradeBlotterControllerKafkaRequiredTest'` in oms-streaming-service passes
- [x] **T-2** Write KafkaRequiredStartupTest: the switch off with no provider fails with the Kafka message and no NoSuchBeanDefinitionException in the chain; with a registered provider, it starts (AC-1, AC-2)
  - files: oms-streaming-service/src/test/java/org/example/streaming/KafkaRequiredStartupTest.java
  - verify: `./gradlew test --tests '*KafkaRequiredStartupTest' --tests '*StreamingServiceApplicationTests'` in oms-streaming-service passes
- [x] **T-3** Add EntitledStreamIntegrationTest#theProviderIsKafka (AC-3)
  - files: oms-streaming-service/src/test/java/org/example/streaming/kafka/EntitledStreamIntegrationTest.java
  - verify: `./gradlew test --tests '*EntitledStreamIntegrationTest'` in oms-streaming-service passes (Docker)
- [x] **T-4** Write KafkaRequiredDocsTest red, then remove the KAFKA_ENABLED pass-through from compose's oms-streaming-service and rewrite the README Configuration sentence (AC-4, AC-5)
  - files: oms-streaming-service/src/test/java/org/example/streaming/KafkaRequiredDocsTest.java, docker-compose.yml, oms-streaming-service/README.md
  - verify: `./gradlew test --tests '*KafkaRequiredDocsTest'` in oms-streaming-service passes, and `docker compose config --quiet` exits 0
- [x] **T-5** Comment the switch in application.yml, add the ObjectProvider note to the EventStreamProvider Javadoc, and add a SPEC-0119 entry to log.md (AC-5)
  - files: oms-streaming-service/src/main/resources/application.yml, oms-streaming-service/src/main/java/org/example/streaming/service/EventStreamProvider.java, oms-knowledge-base/log.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports 0 errors and `node tools/docs-check/docs-check.mjs` exits 0
- [x] **T-6** Run spec verify (AC-1, AC-2, AC-3, AC-4, AC-5)
  - verify: `node specs/tools/spec.mjs verify SPEC-0119` exits 0

## Notes

- T-3 and the full `./gradlew check` need Docker (Testcontainers).
