# Tasks — SPEC-0170: Make live filters match the snapshot's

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

- [x] **T-1** Write a compatibility test failing for the optional `stored` record, then add it to `Execution.avsc`; describe repeated parameters, literal `like`, milliseconds and open ranges in `oms-query-api.yml` (3.5.0); regenerate (AC-3, AC-4, AC-6)
  - files: oms-contracts/src/main/avro/Execution.avsc, oms-contracts/src/main/openapi/oms-query-api.yml, oms-contracts/src/test/java/org/example/common/contracts/ExecutionStoredValuesContractTest.java
  - verify: `cd oms-contracts && ./gradlew check` passes
- [x] **T-2** Add `filter-cases.json` as a test fixture of oms-contracts: the filterable fields with their kind, one row and its cases for orders and for executions, every operator on every kind (AC-1, AC-9)
  - files: oms-contracts/build.gradle, oms-contracts/src/testFixtures/resources/filters/filter-cases.json, oms-core/build.gradle, oms-streaming-service/build.gradle
  - verify: `cd oms-contracts && ./gradlew testFixturesJar` passes and the jar holds `filters/filter-cases.json`
- [x] **T-3** Write `SearchFiltersTest#everyValueOfARepeatedParameterApplies` failing, then add `SearchFilters` and pass `Map<String, List<String>>` from both controllers to both specifications (AC-3)
  - files: oms-core/src/main/java/org/example/oms/api/SearchFilters.java, oms-core/src/main/java/org/example/oms/api/QueryController.java, oms-core/src/main/java/org/example/oms/api/ExecutionViewController.java, oms-core/src/main/java/org/example/oms/service/OrderQueryService.java, oms-core/src/main/java/org/example/oms/service/ExecutionQueryService.java, oms-core/src/main/java/org/example/oms/service/OrderSpecifications.java, oms-core/src/main/java/org/example/oms/service/ExecutionSpecifications.java, oms-core/src/test/java/org/example/oms/api/SearchFiltersTest.java, oms-core/src/test/java/org/example/oms/service/ExecutionSpecificationsTest.java, oms-core/src/test/java/org/example/oms/integration/OrderSpecificationsIntegrationTest.java
  - verify: `cd oms-core && ./gradlew test --tests '*SearchFiltersTest' --tests '*ExecutionSpecificationsTest'` passes
- [x] **T-4** Write `FilterCasesIntegrationTest#theSearchAnswersEveryCase` failing, then add `FilterPredicates` and use it in both specifications (AC-1, AC-3, AC-4)
  - files: oms-core/src/main/java/org/example/oms/service/FilterPredicates.java, oms-core/src/main/java/org/example/oms/service/OrderSpecifications.java, oms-core/src/main/java/org/example/oms/service/ExecutionSpecifications.java, oms-core/src/test/java/org/example/oms/integration/FilterCasesIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests '*FilterCasesIntegrationTest' --tests '*OrderSpecificationsIntegrationTest' --tests '*ExecutionSearchIntegrationTest'` passes
- [x] **T-5** Add `MetamodelServiceTest#theFilterableFieldsAreThoseOfTheSharedCases` (AC-9)
  - files: oms-core/src/test/java/org/example/oms/service/MetamodelServiceTest.java
  - verify: `cd oms-core && ./gradlew test --tests '*MetamodelServiceTest'` passes
- [x] **T-6** Write `ExecutionBustIntegrationTest#theBustRecordNamesTheStoredValues` and `ExecutionCorrectionIntegrationTest#onlyTheCorrectedFillNamesStoredValues` failing, then set `stored` on the record of a taken-off fill (AC-6)
  - files: oms-core/src/main/java/org/example/oms/service/OrderEventAppender.java, oms-core/src/main/java/org/example/oms/mapper/ExecutionMessageMapper.java, oms-core/src/test/java/org/example/oms/integration/ExecutionBustIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/ExecutionCorrectionIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests '*ExecutionBustIntegrationTest' --tests '*ExecutionCorrectionIntegrationTest'` passes
- [x] **T-7** Write the mapper tests failing, then carry `cashOrderQty` on the streamed order, from the message and the snapshot, and the stored values on the streamed fill, not sent to clients (AC-5, AC-6)
  - files: oms-streaming-service/src/main/java/org/example/streaming/model/OrderDto.java, oms-streaming-service/src/main/java/org/example/streaming/model/ExecutionDto.java, oms-streaming-service/src/main/java/org/example/streaming/mapper/OrderMessageMapper.java, oms-streaming-service/src/main/java/org/example/streaming/mapper/ExecutionMessageMapper.java, oms-streaming-service/src/main/java/org/example/streaming/client/OmsQueryClient.java, oms-streaming-service/src/main/java/org/example/streaming/service/KafkaEventStreamProvider.java, oms-streaming-service/src/test/java/org/example/streaming/mapper/OrderMessageMapperTest.java, oms-streaming-service/src/test/java/org/example/streaming/mapper/ExecutionMessageMapperTest.java, oms-ui/frontend/src/types/streaming.ts
  - verify: `cd oms-streaming-service && ./gradlew test --tests '*MapperTest' --tests '*StreamedFieldsTest' --tests '*OmsQueryClientTest'` passes
- [x] **T-8** Write `FilterCasesTest#theLiveFilterAnswersEveryCase`, `FilterFieldsTest#theLiveFilterAcceptsTheFieldsOfTheSharedCases` and the `FilterServiceTest#refuses…` tests failing; then add `FilterFields` and `FilterRefusedException`, compile the filter once in `FilterService`, and take the flags of `MetadataService` from `FilterFields` (AC-1, AC-7, AC-9)
  - files: oms-streaming-service/src/main/java/org/example/streaming/service/FilterFields.java, oms-streaming-service/src/main/java/org/example/streaming/service/FilterRefusedException.java, oms-streaming-service/src/main/java/org/example/streaming/service/FilterService.java, oms-streaming-service/src/main/java/org/example/streaming/service/MetadataService.java, oms-streaming-service/src/test/java/org/example/streaming/service/FilterCasesTest.java, oms-streaming-service/src/test/java/org/example/streaming/service/FilterFieldsTest.java, oms-streaming-service/src/test/java/org/example/streaming/service/FilterServiceTest.java, oms-streaming-service/src/test/java/org/example/streaming/service/MetadataServiceTest.java
  - verify: `cd oms-streaming-service && ./gradlew test --tests '*FilterCasesTest' --tests '*FilterFieldsTest' --tests '*FilterServiceTest' --tests '*MetadataServiceTest'` passes
- [x] **T-9** Write `StreamFilterTest#twoConditionsWithTheSameFieldAndOperatorAreBothSent` and `OmsQueryClientTest#valuesArriveAsTyped` failing; then send every condition, open ranges with their comma, and values as URI variables (AC-3, AC-4)
  - files: oms-streaming-service/src/main/java/org/example/streaming/model/StreamFilter.java, oms-streaming-service/src/main/java/org/example/streaming/model/FilterCondition.java, oms-streaming-service/src/main/java/org/example/streaming/client/OmsQueryClient.java, oms-streaming-service/src/test/java/org/example/streaming/model/StreamFilterTest.java, oms-streaming-service/src/test/java/org/example/streaming/client/OmsQueryClientTest.java
  - verify: `cd oms-streaming-service && ./gradlew test --tests '*StreamFilterTest' --tests '*OmsQueryClientTest'` passes
- [x] **T-10** Write `KafkaEventStreamProviderTest#aLiveUpdateWithTheSameQuantityAndTimeIsSent`, `#anOrderWithACashQuantityPassesItsFilter`, `#aBustedFillStillMatchesItsStoredType` and `#aRefusedFilterSendsAndRequestsNothing`, and `EntitledStreamIntegrationTest#aRefusedFilterEndsTheStreamWithItsReason` failing; then check the filter before the subscription starts and log one warning (AC-2, AC-5, AC-6, AC-7)
  - files: oms-streaming-service/src/main/java/org/example/streaming/service/KafkaEventStreamProvider.java, oms-streaming-service/src/main/java/org/example/streaming/controller/TradeBlotterController.java, oms-streaming-service/src/test/java/org/example/streaming/service/KafkaEventStreamProviderTest.java, oms-streaming-service/src/test/java/org/example/streaming/kafka/EntitledStreamIntegrationTest.java
  - verify: `cd oms-streaming-service && ./gradlew test --tests '*KafkaEventStreamProviderTest' --tests '*EntitledStreamIntegrationTest'` passes
- [x] **T-11** Write the UI service tests failing; then send repeated conditions and one-sided ranges in full, to the query API and on the stream (AC-3, AC-4)
  - files: oms-ui/frontend/src/services/OMSApiService.ts, oms-ui/frontend/src/services/ApiClient.ts, oms-ui/frontend/src/services/RSocketStreamingService.ts, oms-ui/frontend/src/services/OMSApiService.test.ts, oms-ui/frontend/src/services/ApiClient.test.ts, oms-ui/frontend/src/services/RSocketStreamingService.test.ts
  - verify: `cd oms-ui/frontend && npx vitest run src/services` passes
- [x] **T-12** Write `FilterBuilder.test.tsx` "applies a range with only one bound" failing, then apply a range with either bound (AC-4)
  - files: oms-ui/frontend/src/components/FilterBuilder.tsx, oms-ui/frontend/src/components/FilterBuilder.test.tsx
  - verify: `cd oms-ui/frontend && npx vitest run src/components/FilterBuilder.test.tsx` passes
- [x] **T-13** Write `StreamingBlotter.test.tsx` "shows why a filter was refused, and loads the next one" failing, then clear the reason when a new filter is applied (AC-8)
  - files: oms-ui/frontend/src/components/StreamingBlotter.tsx, oms-ui/frontend/src/components/StreamingBlotter.test.tsx
  - verify: `cd oms-ui/frontend && npx vitest run src/components/StreamingBlotter.test.tsx && npx tsc --noEmit` passes
- [x] **T-14** Update FR-025, Query Engine, Query API, Real-time Streaming, `log.md` and the README of the streaming service (AC-1, AC-3, AC-6, AC-7)
  - files: oms-knowledge-base/capabilities/functional-requirements/FR-025-filter-streams.md, oms-knowledge-base/framework/query-engine.md, oms-knowledge-base/domain/interfaces/query-api.md, oms-knowledge-base/capabilities/real-time-streaming.md, oms-knowledge-base/log.md, oms-streaming-service/README.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` and `node tools/docs-check/docs-check.mjs --root .` exit 0
- [x] **T-15** Run the policy check (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-9)
  - files: none
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

<!-- Optional: sequencing constraints, tasks added during implementation and why. -->
