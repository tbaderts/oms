# Tasks — SPEC-0175: Filter a field on several values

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

- [x] **T-1** Describe `__in` for enum fields in the query API, version 3.7.0, and add the shared filter cases with the operator `IN` (AC-3)
  - files: oms-contracts/src/main/openapi/oms-query-api.yml, oms-contracts/src/testFixtures/resources/filters/filter-cases.json
  - verify: `./gradlew check` in oms-contracts passes; `FilterCasesIntegrationTest` and `FilterCasesTest` then fail for the new cases only
- [x] **T-2** Answer a list of values in both searches; an unknown value matches nothing (AC-1, AC-2, AC-3, AC-7)
  - files: oms-core/src/main/java/org/example/oms/service/FilterPredicates.java, oms-core/src/main/java/org/example/oms/service/OrderSpecifications.java, oms-core/src/main/java/org/example/oms/service/ExecutionSpecifications.java, oms-core/src/test/java/org/example/oms/integration/OrderSpecificationsIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/ExecutionSearchIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/QueryEntitlementIntegrationTest.java
  - verify: `./gradlew integrationTest` in oms-core with `--tests` for `OrderSpecificationsIntegrationTest`, `ExecutionSearchIntegrationTest`, `QueryEntitlementIntegrationTest`, `FilterCasesIntegrationTest` passes; the new tests failed before the change
- [x] **T-3** Name `in` among the operators of enum fields in the metamodel (AC-5)
  - files: oms-core/src/main/java/org/example/oms/service/MetamodelService.java, oms-core/src/test/java/org/example/oms/service/MetamodelServiceTest.java
  - verify: `./gradlew test --tests '*MetamodelServiceTest'` in oms-core passes; the extended test failed before
- [x] **T-4** Take the operator `IN` in the live filter, and refuse an unknown value by name and an empty list (AC-3, AC-7)
  - files: oms-streaming-service/src/main/java/org/example/streaming/model/FilterCondition.java, oms-streaming-service/src/main/java/org/example/streaming/service/FilterFields.java, oms-streaming-service/src/main/java/org/example/streaming/service/FilterService.java, oms-streaming-service/src/test/java/org/example/streaming/service/FilterServiceTest.java, oms-streaming-service/src/test/java/org/example/streaming/service/FilterFieldsTest.java
  - verify: `./gradlew test` in oms-streaming-service with `--tests` for `*FilterServiceTest`, `*FilterFieldsTest`, `*FilterCasesTest` passes; the new tests failed before the change
- [x] **T-5** Prove that a row stays while its state is in the list and leaves after it (AC-4)
  - files: oms-streaming-service/src/test/java/org/example/streaming/service/KafkaEventStreamProviderTest.java
  - verify: `KafkaEventStreamProviderTest.aRowStaysWhileItsStateIsInTheList` passes
- [x] **T-6** Send "One of" as `IN` to the stream and as `field__in` to the search (AC-6)
  - files: oms-ui/frontend/src/types/streaming.ts, oms-ui/frontend/src/services/RSocketStreamingService.ts, oms-ui/frontend/src/services/RSocketStreamingService.test.ts, oms-ui/frontend/src/services/OMSApiService.test.ts
  - verify: `npx vitest run src/services/RSocketStreamingService.test.ts src/services/OMSApiService.test.ts` passes
- [x] **T-7** Offer "One of" with a checkbox for each value in the Filter Builder, for enum fields whose metamodel allows it (AC-5)
  - files: oms-ui/frontend/src/components/FilterBuilder.tsx, oms-ui/frontend/src/components/FilterBuilder.scss, oms-ui/frontend/src/components/FilterBuilder.test.tsx
  - verify: `npx vitest run src/components/FilterBuilder.test.tsx` passes; the tests of AC-5 failed before
- [x] **T-8** Keep the values over a reload and between Live and History (AC-6)
  - files: oms-ui/frontend/src/services/savedBlotterState.test.ts, oms-ui/frontend/src/components/StreamingBlotter.test.tsx, oms-ui/frontend/src/components/FilterBuilder.test.tsx
  - verify: `npx vitest run` for the three test files, `npx tsc --noEmit` and `npm run lint` in oms-ui/frontend pass
- [x] **T-9** Update the knowledge base and the README of the streaming service, with the deployment order
  - files: oms-knowledge-base/capabilities/functional-requirements/FR-025-filter-streams.md, oms-knowledge-base/framework/query-engine.md, oms-knowledge-base/domain/interfaces/query-api.md, oms-knowledge-base/ui/admin-ui.md, oms-streaming-service/README.md, oms-knowledge-base/log.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base`, `npm --prefix tools/okf-check test`, `node tools/okf-check/check-kb-refs.mjs` and `node tools/docs-check/docs-check.mjs --root .` exit 0
- [x] **T-10** Run the policy check
  - files: none
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

- The shared cases have no fill without a status: a stored fill always has one (`APPLIED` by default). The case "a field without
  a value" runs on the four enum fields of an order; the fills have two cases on a busted fill in its place.
- The execution search also takes a list for `securityIdSource`, which is an enum there and is not offered by the shared cases.
- Changing the operator from "One of" with several values to another one empties the value, as the design says.
- T-6: "sends One of as field__in" passed before the change as well, since `OMSApiService` puts any operation behind the field. It guards that.
