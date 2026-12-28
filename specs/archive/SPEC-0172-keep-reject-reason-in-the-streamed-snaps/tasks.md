# Tasks — SPEC-0172: Keep reject reason in the streamed snapshot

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

- [x] **T-1** Write the test over the whole way for a rejected order and make it pass: read `rejectReason` (AC-1)
  - files: oms-streaming-service/src/test/java/org/example/streaming/service/SnapshotFieldsTest.java, oms-streaming-service/src/main/java/org/example/streaming/client/OmsQueryClient.java
  - verify: `./gradlew test --tests '*SnapshotFieldsTest.aRejectedOrderHasItsReason'` in oms-streaming-service passes, and failed before the change
- [x] **T-2** Read the notices, and cut their time to milliseconds in the provider (AC-2, AC-3, AC-4)
  - files: oms-streaming-service/src/test/java/org/example/streaming/service/SnapshotFieldsTest.java, oms-streaming-service/src/main/java/org/example/streaming/client/OmsQueryClient.java, oms-streaming-service/src/main/java/org/example/streaming/service/KafkaEventStreamProvider.java
  - verify: `theNoticesEqualThoseOfALiveEvent`, `anOrderWithoutThemHasNone` and `aNoticeThatCannotBeReadFullyKeepsItsText` of `SnapshotFieldsTest` pass
- [x] **T-3** Compare every listed field with a response that has a value in each, written from the generated models (AC-5)
  - files: oms-streaming-service/src/test/java/org/example/streaming/service/SnapshotFieldsTest.java
  - verify: `everyListedOrderFieldHasTheResponsesValue` and `everyListedExecutionFieldHasTheResponsesValue` pass, and the first fails without the changes of T-1 and T-2
- [x] **T-4** Update the knowledge base: real-time streaming, FR-012 and the log
  - files: oms-knowledge-base/capabilities/real-time-streaming.md, oms-knowledge-base/capabilities/functional-requirements/FR-012-expose-reject-reason.md, oms-knowledge-base/log.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base`, `npm --prefix tools/okf-check test`, `node tools/okf-check/check-kb-refs.mjs` and `node tools/docs-check/docs-check.mjs --root .` exit 0
- [x] **T-5** Run the policy check
  - files: none
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

- T-3: the design reads two hand-written JSON files into the generated models to tie them to the contract. The models can be read with Jackson 2 only, which P-12
  forbids. The test makes the rows with those models and writes them as the response instead, as oms-core does. A field that the contract does not have
  does not compile, and the two files are not needed.
- `anOrderWithoutThemHasNone` passed before the change; it guards the case without values.
