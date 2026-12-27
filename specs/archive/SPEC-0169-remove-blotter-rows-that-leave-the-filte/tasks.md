# Tasks — SPEC-0169: Remove blotter rows that leave the filter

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

- [x] **T-1** Write `FilteredRowsTest` failing for the `judge` table, `admits`, `endSnapshot`, the bound and the crossing of the two threads; then add `FilteredRows` (AC-1, AC-3, AC-4, AC-5)
  - files: oms-streaming-service/src/main/java/org/example/streaming/service/FilteredRows.java, oms-streaming-service/src/test/java/org/example/streaming/service/FilteredRowsTest.java
  - verify: `cd oms-streaming-service && ./gradlew test --tests '*FilteredRowsTest'` passes
- [x] **T-2** Write `KafkaEventStreamProviderTest#aRowThatStopsMatchingLeaves`, `#nothingIsSaidAboutRowsNeverSent`, `#aRowThatLeavesDuringTheSnapshotReadLeavesAfterIt`, `#anOlderVersionDoesNotBringARowBack` and `#withoutAFilterNoRowLeaves` failing (the last one passes from the start); then add `OrderEvent.leave` and the filtered path for orders (AC-1, AC-3, AC-4, AC-5, AC-9)
  - files: oms-streaming-service/src/main/java/org/example/streaming/model/OrderEvent.java, oms-streaming-service/src/main/java/org/example/streaming/service/KafkaEventStreamProvider.java, oms-streaming-service/src/test/java/org/example/streaming/service/KafkaEventStreamProviderTest.java
  - verify: `cd oms-streaming-service && ./gradlew test --tests '*KafkaEventStreamProviderTest'` passes
- [x] **T-3** Write `KafkaEventStreamProviderTest#aBustedFillLeavesAStatusFilter` failing, then add `ExecutionEvent.leave` and use the filtered path for executions (AC-2, AC-3)
  - files: oms-streaming-service/src/main/java/org/example/streaming/model/ExecutionEvent.java, oms-streaming-service/src/main/java/org/example/streaming/service/KafkaEventStreamProvider.java, oms-streaming-service/src/test/java/org/example/streaming/service/KafkaEventStreamProviderTest.java
  - verify: `cd oms-streaming-service && ./gradlew test --tests '*KafkaEventStreamProviderTest'` passes
- [x] **T-4** Add `EntitledStreamIntegrationTest#aLeaveEventReachesTheClient`: over real Kafka and RSocket the event arrives with its id and version, and no field of the order (AC-1)
  - files: oms-streaming-service/src/test/java/org/example/streaming/kafka/EntitledStreamIntegrationTest.java
  - verify: `cd oms-streaming-service && ./gradlew test --tests '*EntitledStreamIntegrationTest'` passes
- [x] **T-5** Write the `remove` and `evicted` cases failing, then add both to `RowStore` (AC-5, AC-6)
  - files: oms-ui/frontend/src/services/rowStore.ts, oms-ui/frontend/src/services/rowStore.test.ts
  - verify: `cd oms-ui/frontend && npx vitest run src/services/rowStore.test.ts` passes with "remove"
- [x] **T-6** Write "a row that leaves the filter goes, and comes back when it matches again" and "a paused or hidden blotter drops the row when it is released" failing; then add the `LEAVE` event type and handle it in the blotter, for orders and executions (AC-5, AC-6)
  - files: oms-ui/frontend/src/types/streaming.ts, oms-ui/frontend/src/components/StreamingBlotter.tsx, oms-ui/frontend/src/components/StreamingBlotter.test.tsx
  - verify: `cd oms-ui/frontend && npx vitest run src/components/StreamingBlotter.test.tsx` passes with "a row that leaves the filter"
- [x] **T-7** Write "N of M follows rows that enter and leave" and "M is never smaller than N after a cut snapshot" failing, then count as the design says (AC-7, AC-8)
  - files: oms-ui/frontend/src/components/StreamingBlotter.tsx, oms-ui/frontend/src/components/StreamingBlotter.test.tsx
  - verify: `cd oms-ui/frontend && npx vitest run src/components/StreamingBlotter.test.tsx` passes with "N of M follows"
- [x] **T-8** Add "ignores a leave event" for the detail dialog and the executions list (AC-9)
  - files: oms-ui/frontend/src/hooks/useLiveObject.test.tsx, oms-ui/frontend/src/components/OrderExecutions.test.tsx
  - verify: `cd oms-ui/frontend && npx vitest run src/hooks/useLiveObject.test.tsx src/components/OrderExecutions.test.tsx && npx tsc --noEmit` passes
- [x] **T-9** Update FR-025, Real-time Streaming, Streaming Service, Admin UI, `log.md` and the README of the service (AC-1, AC-6, AC-7)
  - files: oms-knowledge-base/capabilities/functional-requirements/FR-025-filter-streams.md, oms-knowledge-base/capabilities/real-time-streaming.md, oms-knowledge-base/architecture/context/streaming-service.md, oms-knowledge-base/ui/admin-ui.md, oms-knowledge-base/log.md, oms-streaming-service/README.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` and `node tools/docs-check/docs-check.mjs --root .` exit 0
- [x] **T-10** Run the policy check (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-9)
  - files: none
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

- SPEC-0168 has uncommitted changes in `real-time-streaming.md`, `log.md` and the build file of the service. They stay out of
  this ticket's commit.
- T-7 goes one step beyond the design's rule for `entered`: a row that was seen leaving counts again when it comes back,
  also after a cut snapshot. Without it an order that goes in and out of the filter would lower M by one each time.
- T-4 also covers a fill, and a second account's order that must not be mentioned.
