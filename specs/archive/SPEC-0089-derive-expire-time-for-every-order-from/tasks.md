# Tasks — SPEC-0089: Derive expire time for every order from TIF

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

- [x] **T-1** Contracts: remove `OrderDto.tifTimestamp` from the query API, extend the `expireTime` descriptions in the query and command APIs, add `doc` to `OrderMessage.expireTime` and mark `tifTimestamp` deprecated; clean-build oms-contracts (AC-9)
  - files: oms-contracts/src/main/openapi/oms-query-api.yml, oms-contracts/src/main/openapi/oms-cmd-api.yml, oms-contracts/src/main/avro/OrderMessage.avsc
  - verify: `cd oms-contracts && ./gradlew clean build` passes (incl. `OrderMessageCompatibilityTest`), and the generated query `OrderDto` has no `tifTimestamp`
- [x] **T-2** Remove `tifTimestamp` from oms-core: the `Order` entity, `OrderMapper`, `QueryOrderDtoMapper`, `OrderMessageMapper`, `SnapshotDiff.IGNORED` and test usages (AC-9)
  - files: oms-core/src/main/java/org/example/common/model/Order.java, oms-core/src/main/java/org/example/oms/mapper/OrderMapper.java, oms-core/src/main/java/org/example/oms/mapper/QueryOrderDtoMapper.java, oms-core/src/main/java/org/example/oms/mapper/OrderMessageMapper.java, oms-core/src/test/java/org/example/oms/replay/SnapshotDiff.java, oms-core/src/test/java/org/example/oms/mapper/OrderMapperTest.java
  - verify: `cd oms-core && ./gradlew compileJava compileTestJava` passes and `grep -rn tifTimestamp oms-core/src` finds nothing
- [x] **T-3** Changelog `025-drop-tif-timestamp.yaml` (tag, drop `orders.tif_timestamp`, index `idx_orders_state_expire_time`), included from master; test first in `LiquibaseMigrationIntegrationTest#ordersHasNoTifTimestampColumn` (AC-9)
  - files: oms-core/src/main/resources/db/changelog/025-drop-tif-timestamp.yaml, oms-core/src/main/resources/db/changelog/db.changelog-master.yaml, oms-core/src/test/java/org/example/oms/integration/LiquibaseMigrationIntegrationTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.LiquibaseMigrationIntegrationTest'` passes
- [x] **T-4** `ExpireTimePolicy` plus the shared `EndOfDayTimes.parse` helper (the scheduler uses it too), with `oms.expiry.gtc-max-days` in application.yml; write `ExpireTimePolicyTest` first (AC-1, AC-2, AC-3)
  - files: oms-core/src/main/java/org/example/oms/service/endofday/ExpireTimePolicy.java, oms-core/src/main/java/org/example/oms/service/endofday/EndOfDayTimes.java, oms-core/src/main/java/org/example/oms/service/endofday/EndOfDayScheduler.java, oms-core/src/main/resources/application.yml, oms-core/src/test/java/org/example/oms/service/endofday/ExpireTimePolicyTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.endofday.ExpireTimePolicyTest' --tests 'org.example.oms.service.endofday.EndOfDaySchedulerTest'` passes
- [x] **T-5** GTD validation in `ValidateOrderTask` (inject `Clock`); write the failing `ValidateOrderTaskTest#gtdWithoutExpireTimeFails` and `#gtdWithPastExpireTimeFails` first (AC-5)
  - files: oms-core/src/main/java/org/example/oms/service/command/tasks/ValidateOrderTask.java, oms-core/src/test/java/org/example/oms/service/command/tasks/ValidateOrderTaskTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.command.tasks.ValidateOrderTaskTest'` passes
- [x] **T-6** `AssignExpireTimeTask` (order 250), added to the create pipeline in `OrderCreateCommandProcessor`; write `AssignExpireTimeTaskTest` first (AC-1, AC-2, AC-3, AC-4)
  - files: oms-core/src/main/java/org/example/oms/service/command/tasks/AssignExpireTimeTask.java, oms-core/src/main/java/org/example/oms/service/command/OrderCreateCommandProcessor.java, oms-core/src/test/java/org/example/oms/service/command/tasks/AssignExpireTimeTaskTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.command.tasks.AssignExpireTimeTaskTest'` passes
- [x] **T-7** Market order expiry in `BuildMarketOrderTask` (own TIF → policy, otherwise the client's value); write the failing `BuildMarketOrderTaskTest` methods first (AC-6)
  - files: oms-core/src/main/java/org/example/oms/service/place/tasks/BuildMarketOrderTask.java, oms-core/src/test/java/org/example/oms/service/place/BuildMarketOrderTaskTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.place.BuildMarketOrderTaskTest'` passes
- [x] **T-8** Create and place end to end: the new `OrderExpireTimeIntegrationTest` (DAY in DB, query API and message; GTC; GTD kept / DAY ignores client value; REST rejection; no `tifTimestamp` in query JSON) and `OrderPlaceIntegrationTest#marketOrderExpireTimeFollowsItsTimeInForce` (AC-1, AC-3, AC-4, AC-5, AC-6, AC-9)
  - files: oms-core/src/test/java/org/example/oms/integration/OrderExpireTimeIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/OrderPlaceIntegrationTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.OrderExpireTimeIntegrationTest' --tests 'org.example.oms.integration.OrderPlaceIntegrationTest'` passes
- [x] **T-9** Kafka rejection of a GTD create without `expireTime`: `CommandListenerKafkaIntegrationTest#gtdCreateWithoutExpireTimeIsNotPersisted` (AC-5)
  - files: oms-core/src/test/java/org/example/oms/integration/CommandListenerKafkaIntegrationTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.CommandListenerKafkaIntegrationTest'` passes
- [x] **T-10** Expiry by `expireTime`: `OrderRepository.findIdsDueToExpire` and `findIdsExpiredBy` (remove `findIdsToExpire` and `findDayOrderIds`); `OrderExpiryService.expireDue` and `expireAtEndOfDay`; `EndOfDayService` closes expired-by-cutoff orders; the scheduler calls `expireDue`. Write the failing `EndOfDayIntegrationTest#expiryPollExpiresEveryTimeInForceOnceDue` and `#endOfDayClosesOrdersThePollExpiredAfterCutoff` first, then move the existing tests to explicit instants (AC-7)
  - files: oms-core/src/main/java/org/example/oms/repository/OrderRepository.java, oms-core/src/main/java/org/example/oms/service/endofday/OrderExpiryService.java, oms-core/src/main/java/org/example/oms/service/endofday/EndOfDayService.java, oms-core/src/main/java/org/example/oms/service/endofday/EndOfDayScheduler.java, oms-core/src/test/java/org/example/oms/integration/EndOfDayIntegrationTest.java, oms-core/src/test/java/org/example/oms/service/endofday/EndOfDayServiceTest.java, oms-core/src/test/java/org/example/oms/service/endofday/EndOfDaySchedulerTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.EndOfDayIntegrationTest' --tests 'org.example.oms.service.endofday.*'` passes
- [x] **T-11** Fix the other tests affected by GTD validation and the expiry rename (`OrderExpiryCloseIntegrationTest`, `TwoInstanceIntegrationTest`, `EventMetadataIntegrationTest`, any other GTD-in-the-past usages) (AC-7)
  - files: oms-core/src/test/java/org/example/oms/integration/OrderExpiryCloseIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/TwoInstanceIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/EventMetadataIntegrationTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.OrderExpiryCloseIntegrationTest' --tests 'org.example.oms.integration.TwoInstanceIntegrationTest' --tests 'org.example.oms.integration.EventMetadataIntegrationTest'` passes
- [x] **T-12** `ExpireTimeBackfill` startup runner (`oms.expiry.backfill-enabled`, false in the `query` profile); write `ExpireTimeBackfillIntegrationTest` first (AC-8)
  - files: oms-core/src/main/java/org/example/oms/service/endofday/ExpireTimeBackfill.java, oms-core/src/main/resources/application.yml, oms-core/src/main/resources/application-query.yml, oms-core/src/test/java/org/example/oms/integration/ExpireTimeBackfillIntegrationTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.ExpireTimeBackfillIntegrationTest'` passes
- [x] **T-13** oms-ui: remove TIF Timestamp from `DetailPanel`; write the failing `DetailPanel.test.tsx` case first (AC-10)
  - files: oms-ui/frontend/src/components/DetailPanel.tsx, oms-ui/frontend/src/components/DetailPanel.test.tsx
  - verify: `cd oms-ui/frontend && npm test -- --watchAll=false DetailPanel` passes
- [x] **T-14** Knowledge base: order-expiry-and-close, order, domain-model, order-lifecycle, and message-api / query API pages where they list `tifTimestamp` (no AC)
  - files: oms-knowledge-base/capabilities/order-expiry-and-close.md, oms-knowledge-base/domain/model/order.md, oms-knowledge-base/domain/model/domain-model.md, oms-knowledge-base/domain/concepts/order-lifecycle.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0 and `grep -rn tifTimestamp oms-knowledge-base --include=*.md | grep -v archive/` shows only deprecation mentions
- [x] **T-15** Run spec verify (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-9, AC-10)
  - files: —
  - verify: `node specs/tools/spec.mjs verify SPEC-0089` exits 0

- [x] **T-16** Version the breaking query API change: `oms-query-api.yml` `info.version` 2.11.0 → 3.0.0, and the query-api KB page (AC-9)
  - files: oms-contracts/src/main/openapi/oms-query-api.yml, oms-knowledge-base/domain/interfaces/query-api.md
  - verify: `cd oms-contracts && ./gradlew clean build` passes
- [x] **T-17** Strengthen tests: AC-5 REST rejection compares the `order_events` count; AC-6 end to end runs a DAY market order under a GTC client (AC-5, AC-6)
  - files: oms-core/src/test/java/org/example/oms/integration/OrderExpireTimeIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/OrderPlaceIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/TwoInstanceIntegrationTest.java
  - verify: `cd oms-core && ./gradlew test --tests "*OrderExpireTimeIntegrationTest" --tests "*OrderPlaceIntegrationTest" --tests "*TwoInstanceIntegrationTest"` passes
- [x] **T-18** Replace stale "GTD expiry" wording in `Role` javadoc and KB pages with "expiry poll" (no AC)
  - files: oms-core/src/main/java/org/example/oms/service/leadership/Role.java, oms-knowledge-base/domain/model/order-state.md, oms-knowledge-base/capabilities/event-publication.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0
- [x] **T-19** Run spec verify again (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-9, AC-10)
  - files: —
  - verify: `node specs/tools/spec.mjs verify SPEC-0089` exits 0

## Notes

- T-16 to T-19 come from the independent review at verify (NOT MET: unversioned breaking change, weak assertions, stale wording).
- T-1 must run before T-2: removing the entity field only compiles once the generated `OrderDto` has lost it.
- Tests are written before the implementation in each task. T-8 and T-9 are integration tests over T-4 to T-7.
- A peer session has uncommitted edits in `BuildMarketOrderTask` and `order.md` (SPEC-0087 ids). Build on top of them, don't revert them, and wait for a quiet window before T-15 (shared tree).
