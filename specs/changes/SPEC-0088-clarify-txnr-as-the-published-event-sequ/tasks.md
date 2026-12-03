# Tasks — SPEC-0088: Clarify txNr as the published event sequence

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

- [x] **T-1** Write `SequenceFieldDocContractTest` and see it fail: the Avro `eventId` / `orderVersion` docs must name `order_events.version`, and the query `OrderDto.txNr` description must mention `eventVersion` (AC-7)
  - files: oms-contracts/src/test/java/org/example/common/contracts/SequenceFieldDocContractTest.java
  - verify: `cd oms-contracts && ./gradlew test --tests 'org.example.common.contracts.SequenceFieldDocContractTest'` fails on the missing `eventId` doc and `txNr` description
- [x] **T-2** Add the docs to `OrderMessage.eventId`, `Execution.orderVersion` and `OrderExecution.orderVersion`, and the description to query `OrderDto.txNr`; clean-build oms-contracts (AC-7)
  - files: oms-contracts/src/main/avro/OrderMessage.avsc, oms-contracts/src/main/avro/Execution.avsc, oms-contracts/src/main/avro/OrderExecution.avsc, oms-contracts/src/main/openapi/oms-query-api.yml
  - verify: `cd oms-contracts && ./gradlew clean build` passes, including SequenceFieldDocContractTest and the OrderMessage, Execution and OrderExecution compatibility tests
- [x] **T-3** Create `PublishedEventSequenceIntegrationTest` with the `orders`-topic reader helper and `lifecyclePublishesEventIdsOneToFourInOrder`; make it green (AC-1)
  - files: oms-core/src/test/java/org/example/oms/integration/PublishedEventSequenceIntegrationTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.PublishedEventSequenceIntegrationTest.lifecyclePublishesEventIdsOneToFourInOrder'` passes
- [x] **T-4** Add `executionRecordsCarryTheOrderMessagesEventId`; make it green (AC-2)
  - files: oms-core/src/test/java/org/example/oms/integration/PublishedEventSequenceIntegrationTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.PublishedEventSequenceIntegrationTest.executionRecordsCarryTheOrderMessagesEventId'` passes
- [x] **T-5** Add `refusedCommandsConsumeNoVersion` and make it green (AC-3):
  - send a stale `expectedVersion` and an illegal `OrderAcceptCmd`;
  - events, `txNr` and outbox rows stay unchanged;
  - the next fill is n+1.
  - files: oms-core/src/test/java/org/example/oms/integration/PublishedEventSequenceIntegrationTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.PublishedEventSequenceIntegrationTest.refusedCommandsConsumeNoVersion'` passes
- [x] **T-6** Add `concurrentFillsPublishEachVersionOnce` (two pipeline fills in parallel transactions, latch pattern); make it green (AC-4)
  - files: oms-core/src/test/java/org/example/oms/integration/PublishedEventSequenceIntegrationTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.PublishedEventSequenceIntegrationTest.concurrentFillsPublishEachVersionOnce'` passes
- [x] **T-7** Add `bustPublishesTheNextVersion`; make it green (AC-5)
  - files: oms-core/src/test/java/org/example/oms/integration/PublishedEventSequenceIntegrationTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.PublishedEventSequenceIntegrationTest.bustPublishesTheNextVersion'` passes
- [x] **T-8** Add `getOrderReportsTxNrEqualToEventVersion` (`GET /api/query/orders/{orderId}`); make it green (AC-6)
  - files: oms-core/src/test/java/org/example/oms/integration/PublishedEventSequenceIntegrationTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.PublishedEventSequenceIntegrationTest'` passes (all six methods)
- [x] **T-9** Correct the streaming `OrderEvent.eventId` comment
  - files: oms-streaming-service/src/main/java/org/example/streaming/model/OrderEvent.java
  - verify: `grep -n "Database event ID" oms-streaming-service/src/main/java/org/example/streaming/model/OrderEvent.java` finds nothing and `cd oms-streaming-service && ./gradlew compileJava` passes
- [x] **T-10** Update the knowledge base and `CLAUDE.md` (AC-8):
  - the glossary `txNr` row;
  - `state-store.md`;
  - an "Order sequence" paragraph in `message-api.md`;
  - a cross-check of `order.md`.
  - files: oms-knowledge-base/domain/model/glossary.md, oms-knowledge-base/architecture/concepts/state-store.md, oms-knowledge-base/domain/interfaces/message-api.md, CLAUDE.md
  - verify:
    - `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports no errors;
    - the glossary `txNr` row contains `eventId`, `orderVersion`, `eventVersion` and `aggregateVersion`;
    - `grep -n "for optimistic locking" CLAUDE.md` finds nothing;
    - `grep -n "(optimistic locking)" oms-knowledge-base/architecture/concepts/state-store.md` finds nothing.
- [x] **T-11** Run spec verify
  - verify: `node specs/tools/spec.mjs verify SPEC-0088` exits 0

## Notes

- T-2 runs before T-3 so that oms-core compiles against the regenerated contracts jar.
- T-3 to T-8 are characterisation tests of behaviour SPEC-0027 built, so they may pass on the first
  run. If one fails, the fix in the write path it names is part of that task, and it is recorded in
  design.md → Alternatives & Decisions.
