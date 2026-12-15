# Tasks — SPEC-0123: Align tradable instruments with price service search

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
> - [x] **T-1** Imperative summary (AC-1, AC-2)
>   - files: path/one.java, path/two.yaml
>   - verify: `./gradlew test --tests 'org.example.oms…SomeTest'` passes
> ```
>
> Every AC must be covered by at least one task, and every task needs a `verify:` line. Tasks may
> be added during implementation; record why under Notes.

## Tasks

- [x] **T-1** Add `/instruments` (tag Instruments) and `InstrumentDto` to the query API, bump to 3.4.0, and regenerate (AC-4)
  - files: oms-contracts/src/main/openapi/oms-query-api.yml
  - verify: `cd oms-contracts && ./gradlew build` passes, `org.example.common.model.query.InstrumentDto` is generated, and `cd oms-core && ./gradlew openApiGenerateQuery` generates `org.example.common.api.InstrumentsApi#getInstruments`
- [x] **T-2** Commit the price service listing snapshot verbatim and pin its shape with a failing-then-green unit test (AC-1)
  - files: oms-core/src/main/resources/db/changelog/data/029-instrument-listing.csv, oms-core/src/test/java/org/example/oms/model/ReferenceDataSeedTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.model.ReferenceDataSeedTest'` passes (listingSnapshotIsWellFormed; the rollback-list assertion is added in T-3)
- [x] **T-3** Write `InstrumentListingMigrationIntegrationTest` (empty DB, upgrade from 027, timing), then add changelog 029 with staging table, `ON CONFLICT DO NOTHING` insert and rollback list, included from the master changelog (AC-1, AC-2, AC-8)
  - files: oms-core/src/test/java/org/example/oms/integration/InstrumentListingMigrationIntegrationTest.java, oms-core/src/main/resources/db/changelog/029-instrument-listing.yaml, oms-core/src/main/resources/db/changelog/db.changelog-master.yaml, oms-core/src/test/java/org/example/oms/model/ReferenceDataSeedTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.InstrumentListingMigrationIntegrationTest'` and `./gradlew test --tests 'org.example.oms.model.ReferenceDataSeedTest'` pass
- [x] **T-4** Add `OrderValidationIntegrationTest#importedInstrumentIsAccepted` and make it green (AC-3)
  - files: oms-core/src/test/java/org/example/oms/integration/OrderValidationIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.OrderValidationIntegrationTest'` passes (the new test and `unknownInstrumentIsRefused`)
- [x] **T-5** Write `InstrumentQueryControllerWebMvcTest`, then add `InstrumentRepository.findBySymbolInAndActiveTrueOrderBySymbol`, `ReferenceDataService.activeInstruments`, `InstrumentDtoMapper` and `InstrumentQueryController` (AC-4)
  - files: oms-core/src/test/java/org/example/oms/api/InstrumentQueryControllerWebMvcTest.java, oms-core/src/main/java/org/example/oms/api/InstrumentQueryController.java, oms-core/src/main/java/org/example/oms/mapper/InstrumentDtoMapper.java, oms-core/src/main/java/org/example/oms/service/ReferenceDataService.java, oms-core/src/main/java/org/example/oms/repository/InstrumentRepository.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.api.InstrumentQueryControllerWebMvcTest'` passes (missing symbols → 400; a valid call delegates and maps)
- [x] **T-6** Write `InstrumentQueryIntegrationTest#listsActiveInstrumentsAmongTheGivenSymbols` and `#rejectsTooManyOrOverlongSymbols`, extend the 401 test and add `QueryProfileIntegrationTest#servesInstruments`; make them green (AC-4)
  - files: oms-core/src/test/java/org/example/oms/integration/InstrumentQueryIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/ApiAuthenticationIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/QueryProfileIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.InstrumentQueryIntegrationTest' --tests 'org.example.oms.integration.ApiAuthenticationIntegrationTest' --tests 'org.example.oms.integration.QueryProfileIntegrationTest'` passes
- [x] **T-7** Write the failing `OMSApiService.test.ts` cases, then add `OMSApiService.tradableSymbols` and the `TradableInstrument` type (AC-6)
  - files: oms-ui/frontend/src/services/OMSApiService.ts, oms-ui/frontend/src/services/OMSApiService.test.ts, oms-ui/frontend/src/types/types.ts
  - verify: `cd oms-ui/frontend && npx vitest run src/services/OMSApiService.test.ts` passes
- [x] **T-8** Write the failing `OrderEntry.test.tsx` cases (not tradable, fail open), then mark results in `OrderEntry.tsx` and style them (AC-5, AC-6)
  - files: oms-ui/frontend/src/components/OrderEntry.tsx, oms-ui/frontend/src/components/OrderEntry.test.tsx, oms-ui/frontend/src/components/OrderEntry.scss
  - verify: `cd oms-ui/frontend && npx vitest run src/components/OrderEntry.test.tsx` passes
- [x] **T-9** Update the knowledge base: reference-data, query-api, query-engine, order-entry, FR-002 and TD-18 (AC-7)
  - files: oms-knowledge-base/domain/model/reference-data.md, oms-knowledge-base/domain/interfaces/query-api.md, oms-knowledge-base/framework/query-engine.md, oms-knowledge-base/ui/order-entry.md, oms-knowledge-base/capabilities/functional-requirements/FR-002-validate-new-orders.md, oms-knowledge-base/architecture/technical-debt/technical-debt-register.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base`, `node tools/okf-check/check-kb-refs.mjs .` and `node tools/docs-check/docs-check.mjs --root .` exit 0
- [x] **T-10** Run spec verify (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8)
  - verify: `node specs/tools/spec.mjs verify SPEC-0123` exits 0

## Notes

- T-1 comes first: T-5 implements the generated `InstrumentsApi`. T-2 → T-3: the changelog loads the
  file. T-7 → T-8: the component calls the service.
- Integration tests need Docker; get a quiet window with peer sessions before the final verify
  (shared tree).
