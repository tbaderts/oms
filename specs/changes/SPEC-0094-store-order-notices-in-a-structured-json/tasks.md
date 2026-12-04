# Tasks — SPEC-0094: Store order notices in a structured jsonb field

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

- [x] **T-1** Write `ContractDescriptionsTest` (failing), then fix the `expireTime` description in oms-query-api.yml and both `timeInForce` descriptions in oms-cmd-api.yml (AC-9)
  - files: oms-contracts/src/test/java/org/example/common/contracts/ContractDescriptionsTest.java, oms-contracts/src/main/openapi/oms-query-api.yml, oms-contracts/src/main/openapi/oms-cmd-api.yml
  - verify: `cd oms-contracts && ./gradlew test --tests 'org.example.common.contracts.ContractDescriptionsTest'` passes
- [x] **T-2** Add the Avro `NoticeSeverity` and `OrderNotice` types and the optional `OrderMessage.notices` field, plus the OpenAPI `NoticeSeverity`, `OrderNotice` schemas and `OrderDto.notices`; clean-build oms-contracts (AC-6)
  - files: oms-contracts/src/main/avro/NoticeSeverity.avsc, oms-contracts/src/main/avro/OrderNotice.avsc, oms-contracts/src/main/avro/OrderMessage.avsc, oms-contracts/src/main/openapi/oms-query-api.yml
  - verify: `cd oms-contracts && ./gradlew clean build` passes (OrderMessageCompatibilityTest included), and the generated `msg.OrderMessage#getNotices`, `query.OrderDto#getNotices` exist
- [x] **T-3** Add changeset 026-order-notices.yaml (jsonb column `orders.notices`) and include it in the master changelog
  - files: oms-core/src/main/resources/db/changelog/026-order-notices.yaml, oms-core/src/main/resources/db/changelog/db.changelog-master.yaml
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.LiquibaseMigrationIntegrationTest'` passes
- [x] **T-4** Write `OrderNoticesTest` (failing), then add `OrderNotice`, `NoticeSeverity`, `Order.notices` (jsonb) and the `OrderNotices` helper (append copies, truncates to 255, caps at 50) (AC-7)
  - files: oms-core/src/main/java/org/example/common/model/OrderNotice.java, oms-core/src/main/java/org/example/common/model/NoticeSeverity.java, oms-core/src/main/java/org/example/common/model/Order.java, oms-core/src/main/java/org/example/oms/service/notice/OrderNotices.java, oms-core/src/test/java/org/example/oms/service/notice/OrderNoticesTest.java, oms-core/src/main/java/org/example/oms/mapper/OrderMapper.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.notice.OrderNoticesTest'` passes
- [x] **T-5** Write `ApplyLifecycleActionTaskTest` (failing: expire, reject, blank reason, long reason), then add `NoticeKind` to `LifecycleAction` and append notices in `ApplyLifecycleActionTask` (AC-1, AC-3, AC-7)
  - files: oms-core/src/main/java/org/example/oms/service/lifecycle/LifecycleAction.java, oms-core/src/main/java/org/example/oms/service/lifecycle/tasks/ApplyLifecycleActionTask.java, oms-core/src/test/java/org/example/oms/service/lifecycle/tasks/ApplyLifecycleActionTaskTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.lifecycle.tasks.ApplyLifecycleActionTaskTest'` passes
- [x] **T-6** Write `OrderLifecycleCommandProcessorTest#cancelRejectsKeepNoticeHistory` (failing), make it green (AC-4)
  - files: oms-core/src/test/java/org/example/oms/service/lifecycle/OrderLifecycleCommandProcessorTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.lifecycle.OrderLifecycleCommandProcessorTest'` passes
- [x] **T-7** Write `PendingRequestResolverTest#refusedReplaceWritesNotice` and `#refusedCancelWritesNotice` (failing), then append notices in `PendingRequestResolver` (AC-5)
  - files: oms-core/src/main/java/org/example/oms/service/tree/PendingRequestResolver.java, oms-core/src/test/java/org/example/oms/service/tree/PendingRequestResolverTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.tree.PendingRequestResolverTest'` passes
- [x] **T-8** Write the mapper tests (failing), then map notices in oms-core `OrderMessageMapper` and `QueryOrderDtoMapper` (empty list when none) (AC-6)
  - files: oms-core/src/main/java/org/example/oms/mapper/OrderMessageMapper.java, oms-core/src/main/java/org/example/oms/mapper/QueryOrderDtoMapper.java, oms-core/src/test/java/org/example/oms/mapper/OrderMessageMapperTest.java, oms-core/src/test/java/org/example/oms/mapper/QueryOrderDtoMapperTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.mapper.OrderMessageMapperTest' --tests 'org.example.oms.mapper.QueryOrderDtoMapperTest'` passes
- [x] **T-9** Write `MetamodelServiceTest#noticesNotSortableOrFilterable` (failing), then report `notices` as type "notices", not sortable, no operations (AC-6, AC-8)
  - files: oms-core/src/main/java/org/example/oms/service/MetamodelService.java, oms-core/src/test/java/org/example/oms/service/MetamodelServiceTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.MetamodelServiceTest'` passes
- [x] **T-10** Write the expiry integration tests `EndOfDayIntegrationTest#pollExpiryWritesNotice` and `#endOfDayExpiryWritesNotice` (DB, query API, published OrderMessage) and make them green (AC-1, AC-2)
  - files: oms-core/src/test/java/org/example/oms/integration/EndOfDayIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.EndOfDayIntegrationTest'` passes
- [x] **T-11** Write the refusal integration tests `ExchangeWorkflowIntegrationTest#rejectWritesVenueRejectNotice`, `OrderLifecycleIntegrationTest#cancelRejectsKeepNoticeHistory`, `ClientReplaceIntegrationTest#refusedReplaceWritesNoticeOnClientOrder` and make them green (AC-3, AC-4, AC-5)
  - files: oms-core/src/test/java/org/example/oms/integration/ExchangeWorkflowIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/OrderLifecycleIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/ClientReplaceIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.ExchangeWorkflowIntegrationTest' --tests 'org.example.oms.integration.OrderLifecycleIntegrationTest' --tests 'org.example.oms.integration.ClientReplaceIntegrationTest'` passes
- [x] **T-12** Write the streaming tests (failing), then carry notices through oms-streaming-service: `OrderDto.notices`, both mappers, `MetadataService`, and `streamedFields.json` (AC-8)
  - files: oms-streaming-service/src/main/java/org/example/streaming/model/OrderDto.java, oms-streaming-service/src/main/java/org/example/streaming/mapper/OrderMessageMapper.java, oms-streaming-service/src/main/java/org/example/streaming/service/KafkaEventStreamProvider.java, oms-streaming-service/src/main/java/org/example/streaming/service/MetadataService.java, oms-ui/frontend/src/config/streamedFields.json, oms-streaming-service/src/test/java/org/example/streaming/mapper/OrderMessageMapperTest.java, oms-streaming-service/src/test/java/org/example/streaming/service/KafkaEventStreamProviderTest.java, oms-streaming-service/src/test/java/org/example/streaming/service/MetadataServiceTest.java
  - verify: `cd oms-streaming-service && ./gradlew test` passes (StreamedFieldsTest included)
- [x] **T-13** Write the oms-ui tests (failing), then add the `OrderNotice` type, the Notices column formatter in `ColumnConfigService`, the notices rendering in `FieldValue`, and the Notices group in `DetailPanel` (AC-8)
  - files: oms-ui/frontend/src/types/streaming.ts, oms-ui/frontend/src/services/ColumnConfigService.ts, oms-ui/frontend/src/services/ColumnConfigService.test.ts, oms-ui/frontend/src/components/FieldValue.tsx, oms-ui/frontend/src/components/DetailPanel.tsx, oms-ui/frontend/src/components/DetailPanel.test.tsx, oms-ui/frontend/src/components/DetailPanel.scss
  - verify: `cd oms-ui/frontend && CI=true npx react-scripts test --watchAll=false` passes
- [x] **T-14** Log the appended notice type in `ApplyLifecycleActionTask`'s INFO line (P-15)
  - files: oms-core/src/main/java/org/example/oms/service/lifecycle/tasks/ApplyLifecycleActionTask.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.lifecycle.tasks.ApplyLifecycleActionTaskTest'` passes and the log line contains `notice=`
- [x] **T-15** Update the knowledge base: order.md, domain-model.md, order-lifecycle.md, order-expiry-and-close.md, FR-012, the ui order detail/blotter page
  - files: oms-knowledge-base/domain/model/order.md, oms-knowledge-base/domain/model/domain-model.md, oms-knowledge-base/domain/concepts/order-lifecycle.md, oms-knowledge-base/capabilities/order-expiry-and-close.md, oms-knowledge-base/capabilities/functional-requirements/FR-012-expose-reject-reason.md, oms-knowledge-base/ui/
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports 0 errors
- [x] **T-16** Run spec verify
  - verify: `node specs/tools/spec.mjs verify SPEC-0094` exits 0

## Notes

- T-2 before any oms-core or oms-streaming-service code: they compile against the regenerated
  models.
- T-4 also adds `@Mapping(target = "notices", ignore = true)` to `OrderMapper.toOrder`, since the
  entity gains the field there.
- The UI page for T-15 is found with `grep -rl "DetailPanel\|Reject Reason" oms-knowledge-base/ui`.
