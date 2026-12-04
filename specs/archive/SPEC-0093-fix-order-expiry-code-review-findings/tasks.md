# Tasks — SPEC-0093: Fix order expiry code-review findings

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

oms-core commands run in `oms-core/`; unit tests with `./gradlew test --tests '<class>'`, integration
tests with `./gradlew integrationTest --tests '<class>'` (Testcontainers). oms-ui commands run in
`oms-ui/frontend/`.

- [x] **T-1** End of day at the nearest scheduled cutoff: tests first (`EndOfDayTimesTest#nearestCutoff`, `EndOfDaySchedulerTest#endOfDayUsesTheScheduledCutoffWhenFiredEarly`, `#…WhenFiredLate`), then `EndOfDayTimes.nearestCutoff` and `EndOfDayScheduler.endOfDay` (AC-3)
  - files: oms-core/src/main/java/org/example/oms/service/endofday/EndOfDayTimes.java, oms-core/src/main/java/org/example/oms/service/endofday/EndOfDayScheduler.java, oms-core/src/test/java/org/example/oms/service/endofday/EndOfDayTimesTest.java, oms-core/src/test/java/org/example/oms/service/endofday/EndOfDaySchedulerTest.java
  - verify: `./gradlew test --tests 'org.example.oms.service.endofday.EndOfDayTimesTest' --tests 'org.example.oms.service.endofday.EndOfDaySchedulerTest'` passes, after the new tests failed first
- [x] **T-2** GTD checked against the received time, and GTC refused on create: tests first (`ValidateOrderTaskTest#goodTillDateCheckedAgainstReceivedTime`, `#goodTillDateAtReceivedTimeRefused`, `#refusesGoodTillCancel`), then `ValidateOrderTask` (AC-4, AC-8)
  - files: oms-core/src/main/java/org/example/oms/service/command/tasks/ValidateOrderTask.java, oms-core/src/test/java/org/example/oms/service/command/tasks/ValidateOrderTaskTest.java
  - verify: `./gradlew test --tests 'org.example.oms.service.command.tasks.ValidateOrderTaskTest'` passes, after the new tests failed first
- [x] **T-3** Remove the GTC rule from `ExpireTimePolicy` (GTD returns the client's value, GTC throws, no `gtcMaxDays`), update `ExpireTimePolicyTest`, `AssignExpireTimeTaskTest` and every constructor call; drop `oms.expiry.gtc-max-days` (AC-4, AC-5)
  - files: oms-core/src/main/java/org/example/oms/service/endofday/ExpireTimePolicy.java, oms-core/src/main/resources/application.yml, oms-core/src/test/java/org/example/oms/service/endofday/ExpireTimePolicyTest.java, oms-core/src/test/java/org/example/oms/service/command/tasks/AssignExpireTimeTaskTest.java
  - verify: `./gradlew test --tests 'org.example.oms.service.endofday.ExpireTimePolicyTest' --tests 'org.example.oms.service.command.tasks.AssignExpireTimeTaskTest'` passes, and `./gradlew compileTestJava` succeeds
- [x] **T-4** Market order expiry capped and GTC placement refused: tests first (`BuildMarketOrderTaskTest#capsAtClientExpireTime`, `#keepsEarlierOwnExpireTime`, `#goodTillDateTakesClientExpireTime`, `#refusesWhenClientExpireTimeHasPassed`), then `BuildMarketOrderTask` and the GTC check in `ValidatePlacementTask` (AC-4, AC-7)
  - files: oms-core/src/main/java/org/example/oms/service/place/tasks/BuildMarketOrderTask.java, oms-core/src/main/java/org/example/oms/service/place/tasks/ValidatePlacementTask.java, oms-core/src/test/java/org/example/oms/service/place/BuildMarketOrderTaskTest.java
  - verify: `./gradlew test --tests 'org.example.oms.service.place.BuildMarketOrderTaskTest'` passes, after the new tests failed first
- [x] **T-5** Due query with the reason: test first (`OrderExpiryServiceTest#reasonTexts`), then `OrderRepository.findDue` + `DueOrder`, and `OrderExpiryService` reasons by mode; update `EndOfDayServiceTest` for the new repository method (AC-1, AC-5, AC-9)
  - files: oms-core/src/main/java/org/example/oms/repository/OrderRepository.java, oms-core/src/main/java/org/example/oms/service/endofday/OrderExpiryService.java, oms-core/src/test/java/org/example/oms/service/endofday/OrderExpiryServiceTest.java, oms-core/src/test/java/org/example/oms/service/endofday/EndOfDayServiceTest.java
  - verify: `./gradlew test --tests 'org.example.oms.service.endofday.OrderExpiryServiceTest' --tests 'org.example.oms.service.endofday.EndOfDayServiceTest'` passes, after `reasonTexts` failed first
- [x] **T-6** Remove the backfill: delete `ExpireTimeBackfill` and `ExpireTimeBackfillIntegrationTest`, drop `oms.expiry.backfill-enabled` from application.yml and application-query.yml (AC-2)
  - files: oms-core/src/main/java/org/example/oms/service/endofday/ExpireTimeBackfill.java, oms-core/src/test/java/org/example/oms/integration/ExpireTimeBackfillIntegrationTest.java, oms-core/src/main/resources/application.yml, oms-core/src/main/resources/application-query.yml
  - verify: grep for `ExpireTimeBackfill`, `backfill-enabled` and `gtc-max-days` under `oms-core/src` finds nothing (changeset 025's comment excepted); `./gradlew test` passes
- [x] **T-7** Integration tests for expiry and end of day: new `pollExpiresOpenOrderWithoutExpireTime`, `startupHasNoExpireTimeWriter`, `endOfDayAtTheCutoffExpiresOrdersDueThen`, `pollExpiresOpenGoodTillCancelOrders`, `expiryTextSaysWhy`; existing GTC fixtures switched to GTD or DAY (AC-1, AC-2, AC-3, AC-5, AC-9)
  - files: oms-core/src/test/java/org/example/oms/integration/EndOfDayIntegrationTest.java
  - verify: `./gradlew integrationTest --tests 'org.example.oms.integration.EndOfDayIntegrationTest'` passes
- [x] **T-8** Integration tests for create and placement: `OrderExpireTimeIntegrationTest#goodTillCancelOrderIsRejected` (replacing its GTC case), `OrderPlaceIntegrationTest#placementWithGoodTillCancelIsRefused` and `#marketOrderExpiresNoLaterThanItsClientOrder`; the existing GTC placement switched to IMMEDIATE_OR_CANCEL (AC-4, AC-7)
  - files: oms-core/src/test/java/org/example/oms/integration/OrderExpireTimeIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/OrderPlaceIntegrationTest.java
  - verify: `./gradlew integrationTest --tests 'org.example.oms.integration.OrderExpireTimeIntegrationTest' --tests 'org.example.oms.integration.OrderPlaceIntegrationTest'` passes
- [x] **T-9** oms-ui order ticket offers GTD instead of GTC and requires an expire time for it: tests first in `orderTicket.test.ts`, then `orderTicket.ts` and the labels in `OrderEntry.tsx` (AC-6)
  - files: oms-ui/frontend/src/services/orderTicket.ts, oms-ui/frontend/src/services/orderTicket.test.ts, oms-ui/frontend/src/components/OrderEntry.tsx
  - verify: `npm test -- --watchAll=false` in oms-ui/frontend passes, after the new tests failed first
- [x] **T-10** Run the whole oms-core suite to catch other GTC or backfill dependents (AC-1 to AC-9)
  - verify: `./gradlew check` in oms-core passes
- [x] **T-11** Update the knowledge base: GTC withdrawn, no backfill, open orders without an expire time and open GTC orders due at once, nearest scheduled cutoff, expiry texts, market-order cap, oms-ui GTD
  - files: oms-knowledge-base/capabilities/order-expiry-and-close.md, oms-knowledge-base/domain/model/order.md, oms-knowledge-base/domain/concepts/order-lifecycle.md, oms-knowledge-base/ui/order-entry.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports no errors, and none of the pages says new GTC orders are accepted or mentions the backfill as current
- [x] **T-12** Run spec verify
  - verify: `node specs/tools/spec.mjs verify SPEC-0093` exits 0

## Notes

- T-3 comes before T-4 and T-5 because both use `ExpireTimePolicy`'s new constructor.
