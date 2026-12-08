# Tasks — SPEC-0104: Add trading calendar and per-venue sessions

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

- [x] **T-1** Record the baseline of the AC-7 regression tests, then add the `TradingCalendar` record test-first: write `TradingCalendarTest` (`nextSessionEndSkipsWeekendAndHoliday`, `earlyCloseEndsTheSessionEarly`, DST cases 2026-03-08 / 2026-11-01 New York and 2026-03-29 Zurich, `coverageDays`, exactly 17:00 → same day), implement `isTradingDay`, `endOfDayOn`, `sessionEnd`, `nextSessionEnd` (400-day guard), `endOfDayTimes`, `coverageDays` (AC-1, AC-2, AC-8)
  - files: oms-core/src/main/java/org/example/oms/service/calendar/TradingCalendar.java, oms-core/src/test/java/org/example/oms/service/calendar/TradingCalendarTest.java
  - baseline first: before any code change, run `git hash-object` on every existing test file listed in T-15 and paste the hashes under Notes (earlier tickets may leave them modified in the working tree, so `git diff HEAD` alone is not the reference)
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.calendar.TradingCalendarTest'` passes, and the hashes are recorded under Notes
- [x] **T-2** Add `TradingCalendarProperties`, `TradingCalendars` (`from(properties, eodTime, eodZone)` with every validation in the design's table, `everyDay(mic, time, zone)`, MIC keys upper-cased and trimmed), the `EndOfDayTimes.parse(value, property)` overload (old `parse(value)` delegates with `oms.end-of-day.time`) and `TradingCalendarConfig` (`@Bean TradingCalendars`): write `TradingCalendarConfigTest` (`invalidCalendarFailsStartupNamingTheProperty`, `noVenuesGivesAnEveryDayDefaultVenue`) with `ApplicationContextRunner` first (AC-7)
  - files: oms-core/src/main/java/org/example/oms/service/calendar/TradingCalendarProperties.java, oms-core/src/main/java/org/example/oms/service/calendar/TradingCalendars.java, oms-core/src/main/java/org/example/oms/service/calendar/TradingCalendarConfig.java, oms-core/src/main/java/org/example/oms/service/endofday/EndOfDayTimes.java, oms-core/src/test/java/org/example/oms/service/calendar/TradingCalendarConfigTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.calendar.TradingCalendarConfigTest'` and `cd oms-core && ./gradlew test --tests 'org.example.oms.service.endofday.EndOfDayTimesTest'` pass
- [x] **T-3** Add `VenueResolver` (`resolve(orderId, exDestination, securityExchange)` with a WARN naming order id and venue and counter `oms.trading-calendar.unknown-venue{venue}` tagged with the MIC or `OTHER`; `venueOf(...)` without side effects): write `VenueResolverTest` (`resolvesExDestinationThenSecurityExchangeThenDefault`, `unknownVenueFallsBackWithWarnAndCounter`, blank and lower-case input) first (AC-3)
  - files: oms-core/src/main/java/org/example/oms/service/calendar/VenueResolver.java, oms-core/src/test/java/org/example/oms/service/calendar/VenueResolverTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.calendar.VenueResolverTest'` passes
- [x] **T-4** Make `ExpireTimePolicy` venue-aware: Spring constructor `(TradingCalendars, VenueResolver)`, new 6-argument `expireTimeFor`; keep the `(String, ZoneId)` constructor, the 3-argument `expireTimeFor`, `cutoffOn` and `nextCutoff` as the default venue: write `ExpireTimePolicyVenueTest` (`goodTillDateIgnoresTheCalendar`, GOOD_TILL_CANCEL still throws, DAY / IOC / null TIF use the resolved venue's `nextSessionEnd`) first (AC-1, AC-3, AC-6, AC-7)
  - files: oms-core/src/main/java/org/example/oms/service/endofday/ExpireTimePolicy.java, oms-core/src/test/java/org/example/oms/service/endofday/ExpireTimePolicyVenueTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.endofday.ExpireTimePolicyVenueTest'` and `cd oms-core && ./gradlew test --tests 'org.example.oms.service.endofday.ExpireTimePolicyTest'` pass
- [x] **T-5** Pass the order's venue fields to the policy: `AssignExpireTimeTask` (order id, `exDestination`, `securityExchange`) and `BuildMarketOrderTask` (market order id, its resolved `exDestination` computed once into a local and reused for the builder, the client's `securityExchange`; SPEC-0093 cap unchanged); constructors and pipeline positions unchanged (AC-1, AC-3, AC-7)
  - files: oms-core/src/main/java/org/example/oms/service/command/tasks/AssignExpireTimeTask.java, oms-core/src/main/java/org/example/oms/service/place/tasks/BuildMarketOrderTask.java
  - verify: `cd oms-core && ./gradlew test --tests '*AssignExpireTimeTaskTest'` and `cd oms-core && ./gradlew test --tests '*BuildMarketOrderTaskTest'` pass, both test files unmodified
- [x] **T-6** Ship the default calendar: new `trading-calendar.yml` (XNAS, NYSE/Nasdaq full holidays and early closes for 2026 and 2027, end of day 17:00, early closes 14:00, `holidays-covered-until: 2027-12-31`), add `optional:classpath:trading-calendar.yml` to `spring.config.import` in `application.yml`, and a comment-only test copy that shadows it: write `ShippedTradingCalendarTest#shippedCalendarIsValid` (reads the main file by path) and `TradingCalendarTestClasspathTest#testClasspathHasNoShippedVenues` first (AC-7)
  - files: oms-core/src/main/resources/trading-calendar.yml, oms-core/src/main/resources/application.yml, oms-core/src/test/resources/trading-calendar.yml, oms-core/src/test/java/org/example/oms/service/calendar/ShippedTradingCalendarTest.java, oms-core/src/test/java/org/example/oms/service/calendar/TradingCalendarTestClasspathTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.calendar.ShippedTradingCalendarTest'` and `cd oms-core && ./gradlew test --tests 'org.example.oms.service.calendar.TradingCalendarTestClasspathTest'` pass
- [x] **T-7** Prove expiry end to end through the create pipeline: write `TradingCalendarIntegrationTest` (`@TestPropertySource` with XNAS and XSWX calendars) with `dayOrderExpiresAtTheNextTradingSessionEnd`, `earlyCloseSetsTheExpireTime` and `venueDecidesTheCutoff` (orders with symbol `AAPL`, account `ACC-EXP`; assert `orders`, `GET /api/query/orders/{id}` and the `NEW_ORDER` `order_events` snapshot; unknown-venue counter `venue=XLON`), fix any gap (AC-1, AC-2, AC-3)
  - files: oms-core/src/test/java/org/example/oms/integration/TradingCalendarIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.TradingCalendarIntegrationTest'` passes (these three methods)
- [x] **T-8** Add the venue-scoped repository queries (`findDueAt`, `findDueOutside`, `findIdsUnchangedSinceAt`, `findIdsUnchangedSinceOutside`, `findIdsExpiredByAt`, `findIdsExpiredByOutside`, all on `upper(trim(coalesce(nullif(trim(o.exDestination), ''), nullif(trim(o.securityExchange), ''))))`, same select lists and ordering as their unscoped siblings) and the `exDestination` / `securityExchange` fields on `DueOrder` (3-argument constructor kept; `findDue` selects them) (AC-4)
  - files: oms-core/src/main/java/org/example/oms/repository/OrderRepository.java
  - verify: `cd oms-core && ./gradlew compileJava compileTestJava` succeeds and `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.EndOfDayIntegrationTest'` passes (Spring Data validates the new JPQL at startup)
- [x] **T-9** Run end of day per venue in the services: `EndOfDayService.run(venue, cutoff)` and `OrderExpiryService.expireAtEndOfDay(venue, cutoff)` pick the unscoped / `…At` / `…Outside` query through a private `VenueScope`; `run(cutoff)` and `expireAtEndOfDay(cutoff)` mean the default venue; `oms.end-of-day.orders` / `failures` carry `step` and `venue` on every registration and increment (the poll tags `venueOf(...)`), pre-registered per configured venue; old constructors kept as single-venue conveniences: write `EndOfDayServiceVenueTest` (`runForANamedVenueUsesScopedQueries`, `defaultVenueRunExcludesOtherVenues`, `singleVenueUsesUnscopedQueries`) first (AC-4, AC-7)
  - files: oms-core/src/main/java/org/example/oms/service/endofday/EndOfDayService.java, oms-core/src/main/java/org/example/oms/service/endofday/OrderExpiryService.java, oms-core/src/test/java/org/example/oms/service/endofday/EndOfDayServiceVenueTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.endofday.EndOfDayServiceVenueTest'` passes, and `cd oms-core && ./gradlew test --tests '*EndOfDayServiceTest' --tests '*OrderExpiryServiceTest' --tests '*EndOfDayMetricsTest'` passes with those files unmodified
- [x] **T-10** Prove per-venue end of day against Postgres and Kafka: write `PerVenueEndOfDayIntegrationTest#eachVenuesEndOfDayTouchesOnlyItsOrders` (LIVE DAY + FILLED at XSWX and at XNAS; `run("XSWX", cutoff)` expires and closes only the XSWX orders, with `EXP`/`CLOSE` events, published `OrderMessage`s and `oms.end-of-day.orders{step,venue=XSWX}`; XNAS orders unchanged; then `run(cutoff)` expires and closes the XNAS orders), fix any gap (AC-4)
  - files: oms-core/src/test/java/org/example/oms/integration/PerVenueEndOfDayIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.PerVenueEndOfDayIntegrationTest'` passes
- [x] **T-11** Schedule end of day per venue: `EndOfDayScheduler` Spring constructor with `TradingCalendars`; one `CronTrigger` per (venue, end-of-day time) in the venue's zone on the `end-of-day-` thread; `endOfDay(venue, time)` guard (leader only, `nearestCutoff`, INFO "End of day skipped: venue {} has no session on {}", early-close time match, default venue → `run(cutoff)`, others → `run(mic, cutoff)`); old constructor, `endOfDay()`, `cronExpression()` and `zone()` kept: write `VenueEndOfDaySchedulerTest` (`noRunOnHolidayOrWeekendThenRunsOnNextTradingDay`, `earlyCloseRunsOnlyAtTheEarlyTime`, `schedulesOneTriggerPerVenueAndTime`) first (AC-5, AC-7)
  - files: oms-core/src/main/java/org/example/oms/service/endofday/EndOfDayScheduler.java, oms-core/src/test/java/org/example/oms/service/endofday/VenueEndOfDaySchedulerTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.endofday.VenueEndOfDaySchedulerTest'` and `cd oms-core && ./gradlew test --tests 'org.example.oms.service.endofday.EndOfDaySchedulerTest'` (unmodified) pass
- [x] **T-12** Prove stored expire times survive a calendar change: add `TradingCalendarIntegrationTest#storedExpireTimeSurvivesACalendarChange` (DAY order on the main context received 2026-12-25T10:00 New York → 17:00; a `SecondInstance` with XNAS holiday 2026-12-25 reads the same `expireTime`; `expireDue(expireTime − 1 s)` leaves it open, `expireDue(expireTime + 1 s)` writes `EXP`; a GTD order with a client `expireTime` on a configured holiday keeps it), fix any gap (AC-6)
  - files: oms-core/src/test/java/org/example/oms/integration/TradingCalendarIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.TradingCalendarIntegrationTest'` passes (all four methods)
- [x] **T-13** Add the coverage gauge: `TradingCalendarMetrics` (`@ConditionalOnProperty oms.end-of-day.enabled`, `matchIfMissing = true`) registers `oms.trading-calendar.coverage.days{venue}` for venues with `holidays-covered-until`, computed from the injected `Clock` in the venue's zone: write `TradingCalendarMetricsTest#coverageGaugeReportsDaysRemaining` first (AC-8)
  - files: oms-core/src/main/java/org/example/oms/service/calendar/TradingCalendarMetrics.java, oms-core/src/test/java/org/example/oms/service/calendar/TradingCalendarMetricsTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.calendar.TradingCalendarMetricsTest'` passes
- [x] **T-14** Configure `XSIM` as a 24-hour, every-day test venue in compose: on service `oms-core` add `SPRING_APPLICATION_JSON` with `oms.trading-calendar.venues.XSIM` (`zone: America/New_York`, `end-of-day-time: "17:00"`, `non-trading-days: []`); if an earlier ticket already set `SPRING_APPLICATION_JSON` there, merge into it instead of replacing it. XSIM is not added to `trading-calendar.yml`; orders on `XNYS` keep falling back to XNAS with a WARN (accepted) (AC-3)
  - files: docker-compose.yml
  - verify: `docker compose config oms-core` succeeds, its environment shows `SPRING_APPLICATION_JSON` containing `XSIM` and `"non-trading-days":[]`, and that value parses with `node -e "JSON.parse(process.argv[1])" '<value>'`
- [x] **T-15** Confirm the AC-7 regression: the existing end-of-day and expiry tests pass with no source change — `ExpireTimePolicyTest`, `EndOfDayTimesTest`, `EndOfDaySchedulerTest`, `EndOfDayServiceTest`, `OrderExpiryServiceTest`, `EndOfDayMetricsTest`, `AssignExpireTimeTaskTest`, `BuildMarketOrderTaskTest`, `EndOfDayIntegrationTest`, `OrderExpireTimeIntegrationTest`, `OrderPlaceIntegrationTest`, `OrderTreeRippleIntegrationTest`, `EventMetadataIntegrationTest`, `OrderFlowMetricsIntegrationTest` (AC-7)
  - files: none (check only)
  - verify: `cd oms-core && ./gradlew check` passes, and `git hash-object` of each listed test file equals the hash recorded under Notes in T-1
- [x] **T-16** Update the knowledge base: expire time from the venue's next trading session, venue resolution and fallback, per-venue end of day, `oms.trading-calendar.*` configuration and validation, remove "No trading calendar" (`capabilities/order-expiry-and-close.md`); `expireTime` rule (`domain/model/order.md`); close TD-9 with its remaining gaps (`architecture/technical-debt/technical-debt-register.md`); `venue` tag, `oms_trading_calendar_unknown_venue_total`, `oms_trading_calendar_coverage_days` (`infrastructure/observability.md`); XSIM 24h test venue (`infrastructure/local-docker-stack.md`); `capabilities/order-sla-monitoring.md` only if it lists end-of-day meter tags
  - files: oms-knowledge-base/capabilities/order-expiry-and-close.md, oms-knowledge-base/domain/model/order.md, oms-knowledge-base/architecture/technical-debt/technical-debt-register.md, oms-knowledge-base/infrastructure/observability.md, oms-knowledge-base/infrastructure/local-docker-stack.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0, `grep -n "No trading calendar" oms-knowledge-base/capabilities/order-expiry-and-close.md` finds nothing, and TD-9 is marked closed by SPEC-0104
- [x] **T-17** Run spec verify
  - files: none
  - verify: `node specs/tools/spec.mjs verify SPEC-0104` exits 0

## Notes

- Builds on SPEC-0108 (ordered pipeline lists), SPEC-0106 (registry-backed `CommandDispatcher`) and SPEC-0102/0103 (seeded `AAPL` / `ACC-EXP` with high limits), per design assumptions A1–A5. If a class named here moved in those tickets, use its current location; do not restructure it.
- No Liquibase changelog, no contract change, no snapshot change (the SPEC-0111 upcaster rule does not apply).
- Plan-brief decision: compose configures XSIM as a 24h, every-day test venue (T-14); orders on XNYS log unknown-venue WARNs and use XNAS. Accepted; no task silences them.
- Load suite, smoke scripts and the SPEC-0110 e2e journey need nothing else from this ticket: it refuses no order.
- T-1 baseline hashes of the T-15 test files (filled in during implementation):
  (all under `oms-core/src/test/java/`; recorded at HEAD 9a54f48, files unmodified in the working tree)
  - `35ef0f452a5be8e5834985c897ba2148b9f6279f` org/example/oms/service/endofday/ExpireTimePolicyTest.java
  - `06d716ea7658d89f0ed537df78b6f9b346906a8d` org/example/oms/service/endofday/EndOfDayTimesTest.java
  - `9cb0c0b3e63cc6144716b61f4786ec6b0511a3d2` org/example/oms/service/endofday/EndOfDaySchedulerTest.java
  - `6c68e2d4079e5385400938fc27ded7b1b65401f6` org/example/oms/service/endofday/EndOfDayServiceTest.java
  - `10199e51314e9d438b91d4fbe35d1acbbead49ee` org/example/oms/service/endofday/OrderExpiryServiceTest.java
  - `beb9d62233dc2c498d5048376cb57f35a28988a1` org/example/oms/service/endofday/EndOfDayMetricsTest.java
  - `56f514d05d69fc51e970686a7f958002d9922c7c` org/example/oms/service/command/tasks/AssignExpireTimeTaskTest.java
  - `d7bc6bdb601bf7fcaa64ed0aed70b41c7fe78d5c` org/example/oms/service/place/BuildMarketOrderTaskTest.java
  - `099693f24a8ebaccd51c446c6b0505ac1f420e94` org/example/oms/integration/EndOfDayIntegrationTest.java
  - `3fa18c234655377fce44a79ad7089cf70861bd0e` org/example/oms/integration/OrderExpireTimeIntegrationTest.java
  - `28a4a7d5fe7fec5d4544d8f5c41c1f138a197d8b` org/example/oms/integration/OrderPlaceIntegrationTest.java
  - `66d315c4245daa113a5b8b38ca8d648a498d758b` org/example/oms/integration/OrderTreeRippleIntegrationTest.java
  - `c71d2f91fa66a34274a0f3382648ddc4ef8418ec` org/example/oms/integration/EventMetadataIntegrationTest.java
  - `ea1dc94cdbd929673fb43bb68f5c409953a4d7b4` org/example/oms/integration/OrderFlowMetricsIntegrationTest.java
