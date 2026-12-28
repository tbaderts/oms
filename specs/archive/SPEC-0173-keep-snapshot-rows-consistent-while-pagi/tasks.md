# Tasks — SPEC-0173: Keep snapshot rows consistent while paging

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

- [x] **T-1** Describe the id filter and reading on by id in the query API, version 3.6.0, and regenerate (AC-8)
  - files: oms-contracts/src/main/openapi/oms-query-api.yml
  - verify: `./gradlew check` in oms-contracts passes
- [x] **T-2** Let both searches filter on the id, within the entitlement (AC-8)
  - files: oms-core/src/main/java/org/example/oms/service/OrderSpecifications.java, oms-core/src/main/java/org/example/oms/service/ExecutionSpecifications.java, oms-core/src/test/java/org/example/oms/integration/OrderSpecificationsIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/ExecutionSearchIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/QueryEntitlementIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/QueryProfileIntegrationTest.java
  - verify: `./gradlew integrationTest` in oms-core with `--tests` for these four classes passes; the new tests failed before the change
- [x] **T-3** Read a snapshot on from the last row's id, for orders and fills (AC-1, AC-2, AC-5, AC-6)
  - files: oms-streaming-service/src/main/java/org/example/streaming/client/OmsQueryClient.java, oms-streaming-service/src/test/java/org/example/streaming/client/OmsQueryClientTest.java
  - verify: `./gradlew test --tests '*OmsQueryClientTest'` in oms-streaming-service passes; the tests of AC-1, AC-2 and AC-5 failed before
- [x] **T-4** End the snapshot with an error when oms-core ignores the id (AC-7)
  - files: oms-streaming-service/src/main/java/org/example/streaming/client/OmsQueryClient.java, oms-streaming-service/src/test/java/org/example/streaming/client/OmsQueryClientTest.java
  - verify: `./gradlew test --tests '*OmsQueryClientTest.anOmsCoreWithoutTheFilterEndsTheSnapshot'` passes
- [x] **T-5** Prove what a subscriber gets when orders change or appear while the snapshot is read (AC-2, AC-3)
  - files: oms-streaming-service/src/test/java/org/example/streaming/service/KafkaEventStreamProviderTest.java
  - verify: `anOrderCreatedDuringTheSnapshotArrivesLive` and `changesBeforeAndAfterItsPageAreBothShown` pass
- [x] **T-6** Never let a row in the blotter go back to an older version (AC-3, AC-4)
  - files: oms-ui/frontend/src/services/rowId.ts, oms-ui/frontend/src/services/rowStore.ts, oms-ui/frontend/src/components/StreamingBlotter.tsx, oms-ui/frontend/src/services/rowId.test.ts, oms-ui/frontend/src/services/rowStore.test.ts, oms-ui/frontend/src/components/StreamingBlotter.test.tsx
  - verify: `npx vitest run` in oms-ui/frontend passes for the three test files, and `npx tsc --noEmit` exits 0
- [x] **T-7** Update the knowledge base and the README of the streaming service, with the deployment order
  - files: oms-knowledge-base/framework/query-engine.md, oms-knowledge-base/domain/interfaces/query-api.md, oms-knowledge-base/architecture/context/streaming-service.md, oms-knowledge-base/capabilities/real-time-streaming.md, oms-knowledge-base/ui/admin-ui.md, oms-streaming-service/README.md, oms-knowledge-base/log.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base`, `npm --prefix tools/okf-check test`, `node tools/okf-check/check-kb-refs.mjs` and `node tools/docs-check/docs-check.mjs --root .` exit 0
- [x] **T-8** Run the policy check
  - files: none
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

- **T-2:** `ExecutionSpecificationsTest#knowsEveryResponseField` listed `id` as a field that is no filter; it is one now.
- **T-3:** the design says that a row created meanwhile has a higher id than every page still to come. That does not always hold: the
  sequences hand out ids in blocks of 50, so with two oms-core instances the newer row can have the lower id and be in a later page.
  Nothing is lost or doubled: ids of the pages still only go down, the live part is attached before the first page, and the live
  event is dropped by its version. The knowledge base says it this way.
- **T-5:** both tests passed at once. They guard what SPEC-0092 built, which the new paging relies on.
- **T-6:** the synthetic stream of the load harness gave every update after the first the version 2, which the blotter now ignores. It
  counts them up now (`loadHarness/SyntheticStreamingService.ts`, not in the design).
- **T-7:** `ui/admin-ui.md` also no longer names the execution's `status` as History only; it is streamed (found in SPEC-0172).
- **After the acceptance review (not in the design):**
  - A search reads its rows and its count with two statements, and at read committed an order that left between them made a full page
    look like the last one. Both searches now run at repeatable read; `SearchConsistencyIntegrationTest` failed before for orders and
    fills (count 2 instead of 3). The count still decides whether to read on (D3).
  - The paging uses `expand` again, so that a page is released once its rows are passed on. The nested version kept all pages of a
    snapshot in memory until its end.
