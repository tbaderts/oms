# OMS — project guide for the spec workflow

The `spec-*` skills and the spec-reviewer read this file for what is specific to this repository.
It holds the OMS guidance that used to be written into the skills (SPEC-0086).

## Where to read first

- `CLAUDE.md`: architecture, modules, commands and conventions.
- `oms-knowledge-base/` (start at `index.md`). Read the pages that apply fully; each says at the top
  what is built.
  - Concepts: `domain/concepts/`; the domain model: `domain/model/` (order, execution, event log,
    outbox, states, quantities).
  - Framework specs: `framework/state-machine.md`, `task-orchestrator.md`, `validation-engine.md`,
    `exception-handling.md`, `query-engine.md`.
  - Patterns: `architecture/patterns/` (contract-first code generation, Kafka messaging,
    transaction handling, logging and tracing).
  - Decisions: `architecture/decisions/` (ADR-nnn).
  - Testing: `delivery/testing.md`.
- `openwiki/quickstart.md` (the generated code wiki) if it exists. Its pages are generated: never
  hand-edit them.
- Architecture policies: `specs/policies/architecture-policies.md` (P-01 … P-19).

## Structure and closest examples

- Modules: `oms-contracts` (contracts), `oms-kafka-errors` (the Kafka error policy, a plain library
  like oms-contracts), `oms-core` (command and query service), `oms-streaming-service`,
  `oms-exchange-simulator`, `oms-price-service`, `oms-ui`, `oms-knowledge-base`.
- Shared Java code lives in a plain library build included with `includeBuild` (oms-contracts,
  oms-kafka-errors), never as copies in the services. The Kafka error policy classes are imported
  from `org.omslab.kafka.errors`.
- Code paths: controllers in `oms-core/.../api`, command processors in `.../service/command`,
  `.../service/lifecycle` and `.../service/execution`, tasks,
  state machine config, entities.
- Closest example for a new command flow: `OrderLifecycleCommandProcessor` (accept, reject, cancel
  and expire share one pipeline, `OrderLifecycleCommandProcessor#pipeline()`, with the rule table
  `LifecycleAction`), its tasks and `OrderLifecycleCommandProcessorTest`. New command types are
  registered once in `CommandRegistrations`. Design a change as a sibling of the most similar flow.
- State changes go through the state machine and task pipeline, appending to `order_events` via
  `OrderEventAppender`. Kafka is reached only through the transactional outbox (`OutboxRelay`).
- Typical acceptance-criteria observables: HTTP response, row in `orders` / `order_events`, message
  on a topic, metric.

## Contracts and code generation

- All contracts live in `oms-contracts/src/main/openapi/` and `oms-contracts/src/main/avro/`, and
  nowhere else (P-01).
- Regenerate the models: `cd oms-contracts && ./gradlew build`. Regenerate the API interfaces:
  `cd oms-core && ./gradlew openApiGenerateCmd openApiGenerateQuery` (oms-price-service and oms-ui:
  `openApiGenerateMarketData`).
- Never touch `build/generated` (P-03). After changing an embedded `.avsc`, clean-build
  oms-contracts.
- Schema changes: a new numbered Liquibase changelog in `oms-core/src/main/resources/db/changelog/`
  (next number after the highest), included from `db.changelog-master.yaml`. Never modify an
  applied changeset (P-07).

## Tests

- JUnit 5 and Mockito for logic. Integration tests extend `AbstractKafkaPostgresIntegrationTest`
  (Testcontainers) when persistence or Kafka is involved.
- One test class: `cd <module> && ./gradlew test --tests '<fully.qualified.ClassName>'`, for example
  `cd oms-core && ./gradlew test --tests 'org.omslab.core.api.CommandControllerWebMvcTest'`.
- oms-core has two test tasks (SPEC-0091): `test` (no Docker) and `integrationTest` (classes tagged
  `@Tag("integration")`, inherited from `AbstractKafkaPostgresIntegrationTest`). Run one integration
  class with `./gradlew integrationTest --tests '<class>'`; a new class that starts Testcontainers
  without the base class tags itself, or `test` fails it (`TestTierGuard`). `check` runs both. From the
  repository root, `./gradlew buildAll` runs only unit tests; `./gradlew checkAll` runs everything.
- Reports after a run: `<module>/build/test-results/test/TEST-*.xml`, and in oms-core also
  `build/test-results/integrationTest/` (check for `<failure>` and `<skipped>`).
- `spec verify` can take several minutes (Testcontainers). A contracts change also verifies
  oms-core, oms-streaming-service, oms-exchange-simulator and oms-price-service (`impacts`). A change to the order flow
  or to mission-control also runs the scenarios on the running stack (module `stack`, about 4 minutes, needs Docker):
  `oms-knowledge-base/delivery/testing.md`, "In `spec verify`".

## Correctness hazards to check in review

- Quantity and price arithmetic and rounding.
- State left inconsistent on exceptions; transaction boundaries.
- Duplicate Kafka delivery (consumer idempotency).
- Concurrent updates of the same order (`version`, optimistic locking).
- An unknown order; null handling from optional contract fields.
- An event appended for every state change (P-05), outbox only (P-06), changelog immutability
  (P-07), idempotency (P-08), state machine and task pipeline (P-10).

## Documentation

Behaviour, lifecycle or domain changes update the matching `oms-knowledge-base/` page in the same
ticket (P-19). Check it with `node tools/okf-check/okf-check.mjs oms-knowledge-base`.
