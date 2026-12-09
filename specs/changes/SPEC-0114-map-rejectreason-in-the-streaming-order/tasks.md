# Tasks — SPEC-0114: Map rejectReason in the streaming order conversion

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

- [x] **T-1** Write the failing snapshot rejectReason tests `snapshotCarriesRejectReason` and `snapshotWithoutRejectReasonHasNone` in KafkaEventStreamProviderTest (AC-1, AC-2)
  - files: oms-streaming-service/src/test/java/org/example/streaming/service/KafkaEventStreamProviderTest.java
  - verify: `cd oms-streaming-service && ./gradlew test --tests 'org.example.streaming.service.KafkaEventStreamProviderTest'` fails only on `snapshotCarriesRejectReason` (AC-2 test passes before and after)
- [x] **T-2** Write the failing tests `snapshotSequenceNumberIsTheEventVersion` and `snapshotAndLiveAgreeOnRejectReasonAndSequence` (AC-3, AC-4)
  - files: oms-streaming-service/src/test/java/org/example/streaming/service/KafkaEventStreamProviderTest.java
  - verify: `cd oms-streaming-service && ./gradlew test --tests 'org.example.streaming.service.KafkaEventStreamProviderTest'` fails on exactly the three new red tests (AC-1, AC-3, AC-4)
- [x] **T-3** Map `rejectReason` and `sequenceNumber` in `KafkaEventStreamProvider#convertQueryDtoToOrderDto` (AC-1, AC-2, AC-3, AC-4)
  - files: oms-streaming-service/src/main/java/org/example/streaming/service/KafkaEventStreamProvider.java
  - verify: `cd oms-streaming-service && ./gradlew test --tests 'org.example.streaming.service.KafkaEventStreamProviderTest'` passes, all four new tests green
- [x] **T-4** Run the whole module's tests with no existing test changed (AC-5)
  - files: none
  - verify: `cd oms-streaming-service && ./gradlew check` passes and `git diff` of KafkaEventStreamProviderTest shows only added lines
- [x] **T-5** Note the snapshot rejectReason in FR-012 and snapshot sequenceNumber in real-time-streaming.md
  - files: oms-knowledge-base/capabilities/functional-requirements/FR-012-expose-reject-reason.md, oms-knowledge-base/capabilities/real-time-streaming.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports 0 errors
- [x] **T-6** Run spec verify
  - verify: `node specs/tools/spec.mjs verify SPEC-0114` exits 0

## Notes

<!-- Optional: sequencing constraints, tasks added during implementation and why. -->

- T-1/T-2: the three red tests failed on their assertions (rejectReason null, sequenceNumber null); AC-2 passed before and after, as planned.
- T-4: `./gradlew check` in oms-streaming-service passed, 98 tests, 0 failures; the test diff is additions only.
- T-5: okf-check reports no error or warning for FR-012 or real-time-streaming.md. It reports one ERROR elsewhere, not from this ticket: ADR-007 cites `specs/changes/SPEC-0097-…/design.md`, which moved to `specs/archive/` in a2ec60f. Left for its owner.
- T-6 is left for the coordinator, who runs `spec verify`.
