# Tasks — SPEC-0103: Add pre-trade limits per account

> **Stage 3 of 3 — the executable plan.** The implement stage works top to bottom and ticks each
> box only when its `verify:` check passes. Keep tasks small (one focused change, about one
> red→green cycle) and in dependency order.

## Tasks

All paths are under `oms-core/` unless they start with another module. `src/main/java/org/example/oms`
is written `…/oms`, and `src/test/java/org/example/oms` is written `test/…/oms`. Unit tests run with
`cd oms-core && ./gradlew test --tests '<class>'`, integration tests with
`cd oms-core && ./gradlew integrationTest --tests '<class>'`.

Prerequisite: SPEC-0107, 0106, 0108, 0109, 0111 and 0102 are done (design A1–A5). Before T-1, confirm
in the code that 0102's `account` table is keyed by `account_id`, what its rule declaration is called
(`OrderRules` in its design) and that `ReferenceDataFixtures.activeAccount` exists. Where a name
differs, use the real one and record it under Notes.

- [x] **T-1** Add the changelog `<NNN>-account-limits.yaml` (next free changelog number at implementation time), test first (AC-7, AC-3)
  - First extend `LiquibaseMigrationIntegrationTest` (failing): the `account_limit` table, `orders.reference_px` and `idx_orders_account_state` exist; each of `load-account`, `ACC-PERF`, `ACC-SMOKE`, `ACC-EXP`, `ACC-1` and `A1` has a USD limit row with the default values; the `account` and `account_limit` row counts are equal.
  - Then the changelog, included from `db.changelog-master.yaml` after 0102's reference-data changelog, no context. Changesets, each with a rollback: tag `before-<NNN>-account-limits`; `account_limit` (PK `account`, `max_order_qty NUMERIC(18,8)`, `max_order_notional` and `max_open_exposure NUMERIC(28,8)`, `currency VARCHAR(3)`, all not null) with `ck_account_limit_positive` and `fk_account_limit_account` → `account(account_id)`; nullable `orders.reference_px NUMERIC(18,8)`; index `idx_orders_account_state` on `orders(account, state)`; seed `INSERT INTO account_limit … SELECT a.account_id, 10000000, 1000000000, 10000000000000, 'USD' FROM account a ON CONFLICT (account) DO NOTHING`.
  - files: src/main/resources/db/changelog/<NNN>-account-limits.yaml, src/main/resources/db/changelog/db.changelog-master.yaml, test/…/oms/integration/LiquibaseMigrationIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.LiquibaseMigrationIntegrationTest'` passes

- [x] **T-2** Map the new schema and extend the account test fixture (AC-1, AC-7)
  - `AccountLimit` entity in `org.example.oms.model` (`@Table(name = "account_limit")`, Lombok `@Getter @NoArgsConstructor @AllArgsConstructor @Builder`); `AccountLimitRepository` with `findById` and `@Lock(PESSIMISTIC_WRITE) findLockedByAccount`; `Order.referencePx` (`@Column(name = "reference_px")`); `OrderMapper` ignores `referencePx`.
  - 0102's `ReferenceDataFixtures.activeAccount` also inserts a default limit row (`on conflict do nothing`), so accounts registered by existing tests keep working. Add `accountWithLimits(JdbcTemplate, account, maxQty, maxNotional, maxExposure, currency)` and `accountWithoutLimits(JdbcTemplate, account)` for the limit tests.
  - files: …/oms/model/AccountLimit.java, …/oms/repository/AccountLimitRepository.java, src/main/java/org/example/common/model/Order.java, …/oms/mapper/OrderMapper.java, test/…/oms/integration/ReferenceDataFixtures.java (0102's location)
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.LiquibaseMigrationIntegrationTest'` passes (the context starts and `ddl-auto: validate` accepts both entities), and `cd oms-core && ./gradlew test` passes

- [x] **T-3** Update snapshot fixtures for the additive `referencePx` field (AC-5)
  - Where a replay, snapshot or event test compares whole snapshots or golden JSON, add the null `referencePx`. `OrderEventSchemaVersion.CURRENT` stays 2 and no upcast step is added (SPEC-0111 additive rule).
  - files: test/…/oms/replay/*, test/…/oms/model/OrderEventSchemaVersionTest.java, test/…/oms/mapper/OrderEventDtoMapperTest.java, golden fixtures under src/test/resources if any
  - verify: `cd oms-core && ./gradlew test` passes and `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.EventMetadataIntegrationTest'` passes

- [x] **T-4** Add the price-service reference price source, test first (AC-6, AC-5)
  - First `PriceServiceReferencePriceSourceTest` against a JDK `HttpServer`: `notFoundIsNoQuote`, `unreachableIsUnavailable`, `slowAnswerTimesOutWithinFiveSeconds`, `lastNullOrNonPositiveIsNoQuote`, `serverErrorIsUnavailable`, `quotedLastIsReturned`.
  - Then `ReferencePrice` (record: `Optional<BigDecimal> price`, `reason` `QUOTED` / `NO_QUOTE` / `UNAVAILABLE`), `ReferencePriceSource`, `PriceServiceReferencePriceSource` (`RestClient`, `GET /api/market-data/quotes/{symbol}`, generated `Quote`, WARN with symbol and elapsed ms on failure, mirroring `PriceServiceQuoteClient`), `PriceServiceConfig` (connect 1 s, read 3 s) and the `oms.pre-trade.price-service.{url,connect-timeout,read-timeout}` block in `application.yml`.
  - files: …/oms/service/limits/ReferencePrice.java, …/oms/service/limits/ReferencePriceSource.java, …/oms/service/limits/PriceServiceReferencePriceSource.java, …/oms/config/PriceServiceConfig.java, src/main/resources/application.yml, test/…/oms/service/limits/PriceServiceReferencePriceSourceTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.limits.PriceServiceReferencePriceSourceTest'` passes

- [x] **T-5** Add the integration-test price stub (AC-5, AC-6)
  - `StubReferencePrices`: `@TestConfiguration`, `@Primary ReferencePriceSource`, quotes 100 by default, per-test price / `NO_QUOTE` / `UNAVAILABLE`, records requested symbols, `reset()`, `@ConditionalOnProperty(name = "oms.test.stub-reference-prices", havingValue = "true", matchIfMissing = true)`. `AbstractKafkaPostgresIntegrationTest` `@Import`s it and resets it in `@AfterEach`.
  - files: test/…/oms/integration/StubReferencePrices.java, test/…/oms/integration/AbstractKafkaPostgresIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.LiquibaseMigrationIntegrationTest'` passes with the stub imported

- [x] **T-6** Add `PreTradeLimitService` and the exposure query, test first (AC-2, AC-3, AC-4, AC-5, AC-11)
  - First `PreTradeLimitServiceTest`: `checkPriceUsesPriceForLimitAndStopLimitAndStopPxForStop`, `marketCheckPriceIsQuoteLast`, `limitOrderNeverCallsReferencePriceSource` (Mockito `verifyNoInteractions`), `notionalIsExactWithoutRounding`, `openExposureLocksLimitRowBeforeSumming` (`InOrder`).
  - Then `PreTradeLimitService` (`limitsFor`, `checkPrice`, `notional`, `openExposure` calling `findLockedByAccount` before `sumOpenExposure`, message builders with plain-string numbers) and `OrderRepository#sumOpenExposure(String account)` with the design's JPQL (gross, `leavesQty`, states NEW/UNACK/LIVE, price / stopPx / referencePx by `ordType`, children of a CLI parent excluded).
  - files: …/oms/service/limits/PreTradeLimitService.java, …/oms/repository/OrderRepository.java, test/…/oms/service/limits/PreTradeLimitServiceTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.limits.PreTradeLimitServiceTest'` passes

- [x] **T-7** Append the six limit rules to the 0102 rule list, with the refusal metric, test first (AC-1, AC-2, AC-3, AC-5, AC-6, AC-7, AC-10)
  - First `PreTradeLimitRulesTest`, one passing and one refusing case per rule id with the exact messages: `maxOrderQty_refusesAboveAndAcceptsEqual`, `maxOrderNotional_refusesAboveAndAcceptsEqual`, `maxOpenExposure_refusesAboveAndAcceptsEqual`, `accountHasLimits_refusesMissingRow`, `limitCurrencyMatches_refusesOtherCurrencyCaseInsensitive`, `referencePriceAvailable_refusesNoQuoteAndUnavailable_andSetsReferencePx`, `rulesSkipNonCreateAndResentCreate`, `refusalIncrementsCounterWithLimitTag`.
  - Then `PreTradeLimitMetrics` (counter `oms.pretrade.limit.refusals`, tag `limit`) and the rules `account-has-limits`, `limit-currency-matches`, `reference-price-available`, `max-order-qty`, `max-order-notional`, `max-open-exposure`, in that order after all of 0102's rules. Each applies to `OrderCreateCmd` only and skips a create whose `(sessionId, clOrdId)` exists (checked once with `existsBySessionIdAndClOrdId`, cached in the context). Shared values go in context metadata `preTrade.limits` / `preTrade.checkPrice`. Each refusal increments the counter with its `limit` tag and logs one INFO line (account, clOrdId, rule id, limit, attempted value). If 0102's rule check sees only the `Order`, widen it to the `OrderTaskContext` in the same declaration (A1).
  - files: …/oms/service/limits/PreTradeLimitMetrics.java, the 0102 rule declaration, test/…/oms/service/limits/PreTradeLimitRulesTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.limits.PreTradeLimitRulesTest'` passes, and `cd oms-core && ./gradlew test` passes (it includes 0102's rule coverage guard)

- [x] **T-8** Integration: quantity, notional, missing limits and duplicates (AC-1, AC-2, AC-7)
  - Write `PreTradeLimitIntegrationTest` with `orderQuantityAboveLimitIsRefusedAndExactLimitAccepted`, `orderNotionalAboveLimitIsRefusedAndStopValuedAtStopPx`, `accountWithoutLimitRecordIsRefused`, `resentCreateIsStillReportedAsDuplicate`. Each refusal asserts 400, `FAILED`, the message, and unchanged `orders` / `order_events` / outbox counts. Make them green.
  - files: test/…/oms/integration/PreTradeLimitIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.PreTradeLimitIntegrationTest'` passes

- [x] **T-9** Integration: open exposure after cancel, fills and placement (AC-3, AC-4, AC-11)
  - Add `openExposureRefusesUntilFirstOrderCancelled`, `openExposureReleasedWhenFirstOrderFilled`, `partialFillReducesExposure`, `placedMarketOrderNotCountedTwice`.
  - files: test/…/oms/integration/PreTradeLimitIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.PreTradeLimitIntegrationTest'` passes

- [x] **T-10** Integration: MARKET orders valued at the quote (AC-5)
  - Add `marketOrderValuedAtQuoteLastAndLimitOrderDoesNotAskPriceService`: the stub quotes 50; MARKET 3,000 is refused, 2,000 is accepted with stored `referencePx` 50, the next MARKET is refused on exposure, and a LIMIT create leaves the stub's request log empty.
  - files: test/…/oms/integration/PreTradeLimitIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.PreTradeLimitIntegrationTest'` passes

- [x] **T-11** Integration: price service silent or without a quote (AC-6)
  - Write `PreTradeLimitPriceServiceIntegrationTest#marketOrderRefusedWhenPriceServiceSilent` with `oms.test.stub-reference-prices=false` and the URL on a JDK `HttpServer` that never answers, plus a second case answering 404. The POST answers 400 within 5 s with "No reference price is available", and nothing is written.
  - files: test/…/oms/integration/PreTradeLimitPriceServiceIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.PreTradeLimitPriceServiceIntegrationTest'` passes

- [x] **T-12** Integration: concurrent creates spend exposure once (AC-8)
  - Write `PreTradeLimitConcurrencyIntegrationTest#concurrentCreatesSpendExposureOnce`: 10 threads behind a `CountDownLatch` POST 1,000 @ 100 for one account with a 150,000 exposure limit; exactly one 201, nine 400s naming open exposure, and `sumOpenExposure` = 100,000.
  - files: test/…/oms/integration/PreTradeLimitConcurrencyIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.PreTradeLimitConcurrencyIntegrationTest'` passes

- [x] **T-13** Integration: Kafka refusal is acknowledged, not dead-lettered (AC-9)
  - Write `PreTradeLimitKafkaIntegrationTest#limitBreachOnCommandsTopicIsRefusedAckedNotDeadLettered`: command log `REFUSED` with the limit message, no orders row, offset committed, nothing on the commands dead-letter topic within the error-policy window.
  - files: test/…/oms/integration/PreTradeLimitKafkaIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.PreTradeLimitKafkaIntegrationTest'` passes

- [x] **T-14** Integration: refusal metric per limit type (AC-10)
  - Add `refusalCounterIncrementsPerLimitType`: read `/actuator/prometheus` before and after one refusal each of qty, notional and exposure; `oms_pretrade_limit_refusals_total` with `limit="order_qty"`, `"order_notional"` and `"open_exposure"` each rise by 1. Read unauthenticated; SPEC-0098 adds the ops token later (design A6).
  - files: test/…/oms/integration/PreTradeLimitIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.PreTradeLimitIntegrationTest'` passes

- [x] **T-15** Wire compose and check the repository's MARKET callers (AC-5, AC-6)
  - The `oms-core` service gets `OMS_PRICE_SERVICE_URL: http://price-service:8098` and `depends_on: price-service`.
  - Grep the MARKET-order callers: `LoadSuiteRunnerTest` (`load-account`, AAPL), `lgtm-smoke-test.ps1` and `query-service-smoke-test.ps1` (`ACC-SMOKE`), `instrumentation-overhead.ps1` (`ACC-PERF`), and the SPEC-0110 e2e journey (`ACC-SMOKE`) if it exists by now. Each must use a symbol the price service seeds (AAPL, IBM, INTC, MSFT, NVDA) and a USD or empty `settlCurrency`. Record any mismatch under Notes and report it; do not edit another ticket's files.
  - files: docker-compose.yml
  - verify: `docker compose config --quiet` exits 0, `docker compose config` shows `OMS_PRICE_SERVICE_URL` and `price-service` under `depends_on` for `oms-core`, and the grep finds no MARKET caller on an unseeded symbol or a non-USD `settlCurrency`

- [x] **T-16** Run the whole oms-core suite and fix test setups the new rules break (AC-1, AC-5, AC-7)
  - Fix only test setups (missing limit rows, symbols, currencies); never weaken a rule.
  - files: test/…/oms/** (only where needed)
  - verify: `cd oms-core && ./gradlew check` passes

- [x] **T-17** Update the knowledge base (AC-1, AC-2, AC-3, AC-5, AC-6, AC-7, AC-10)
  - New `capabilities/functional-requirements/FR-0xx-enforce-pre-trade-limits.md` (next free FR number): the three limits, notional and exposure, fail-closed cases, the USD rule (non-USD instruments refused for USD-limit accounts), open MARKET orders from before deployment counting as zero exposure, the gaps on replace and placement, and the metric. Register it in `functional-requirements/index.md` and link it from FR-002.
  - Also `capabilities/order-capture.md`, `domain/concepts/order-lifecycle.md` §5.3, `framework/validation-engine.md` (the six rules), `architecture/context/price-service.md` (oms-core as consumer, 1 s / 3 s, fail closed), `domain/model/order.md` (`referencePx`), 0102's reference-data page (`account_limit`, seed defaults, a new account needs a limit row) and `domain/model/glossary.md` (order notional, open exposure, reference price).
  - files: oms-knowledge-base/capabilities/functional-requirements/FR-0xx-enforce-pre-trade-limits.md, oms-knowledge-base/capabilities/functional-requirements/index.md, oms-knowledge-base/capabilities/order-capture.md, oms-knowledge-base/domain/concepts/order-lifecycle.md, oms-knowledge-base/framework/validation-engine.md, oms-knowledge-base/architecture/context/price-service.md, oms-knowledge-base/domain/model/order.md, oms-knowledge-base/domain/model/glossary.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0

- [x] **T-18** Run spec verify
  - verify: `node specs/tools/spec.mjs verify SPEC-0103` exits 0

## Notes

- **Account set (plan brief).** The limit seed is an insert-select over 0102's `account` table, so every
  account 0102 seeds gets the default USD limits. T-1 asserts it explicitly for the orchestrator's set:
  `load-account`, `ACC-PERF`, `ACC-SMOKE`, `ACC-EXP`, `ACC-1` and `A1`. If one is missing, the gap is in
  0102's seed: stop and report it rather than adding accounts in this ticket's changelog.
- **Correction to the design (plan brief).** The SPEC-0110 e2e journey uses `ACC-SMOKE`, not `ACC-1`,
  and there is no `ACC-E2E`. Venue XSIM. `ACC-SMOKE` is covered by the seed; T-15 only checks the
  journey's symbol and currency.
- **0102 key column.** 0102's design keys `account` by `account_id`, so the FK references
  `account(account_id)` and the seed selects `a.account_id` (the fallback named in design A2).
- **Accepted decisions:** non-USD instruments are refused for USD-limit accounts; open MARKET orders
  created before deployment count as zero exposure. T-17 documents both.
- **SPEC-0098 follow-up:** the AC-10 test reads `/actuator/prometheus` unauthenticated; 0098 adds the
  ops test token when it closes actuator.
- No task needs a human step (no commit, no manual action).
- **Implementation notes (2026-12-05).**
  - Prerequisites confirmed: 0102's `account` table is keyed by `account_id`; the rule declaration is
    `OrderRules`; `ReferenceDataFixtures.activeAccount` exists. The changelog is `028-account-limits.yaml`.
  - The rule input is widened as A1 allows: `OrderRuleInput` gains the `OrderTaskContext`
    (a two-argument constructor keeps 0102's tests unchanged). `ValidateOrderTask` passes its context.
  - The six rule ids also have pass/refuse cases in `OrderRulesTest.CASES`, because 0102's guard there
    requires a case for every declared rule; `PreTradeLimitRulesTest` covers them in depth.
  - The refusal metric and INFO log are recorded by `PreTradeLimitService.refused(...)`, called from each
    limit rule's message function, which `OrderRule.evaluate` calls only on refusal.
  - MARKET_ON_CLOSE has no price either, so it is valued like MARKET (fail closed without a quote).
  - The price-service `RestClient` is built with oms-core's `ObservationRegistry` (no `RestClient.Builder`
    bean exists without a new dependency), so its calls are traced.
  - T-3: no replay, golden or snapshot test needed a change; `SnapshotUpcastIntegrationTest`,
    `EventMetadataIntegrationTest` and the upcaster unit tests stay green with `CURRENT` = 2.
  - A resent create with a new commandId is answered, as before this ticket, 400 `FAILED` "Duplicate
    order for sessionId=… and clOrdId=…" (409 is for a repeated commandId). The test asserts that answer,
    not a limit refusal.
  - T-15 grep: every MARKET caller uses AAPL (in the price-service seed) and a USD or empty
    `settlCurrency`: `LoadSuiteRunnerTest` (`load-account`, USD), `lgtm-smoke-test.ps1` and
    `query-service-smoke-test.ps1` (`ACC-SMOKE`, none / USD), `instrumentation-overhead.ps1`
    (`ACC-PERF`, none), `oms-ui/frontend/e2e/order-fill.spec.ts` (`ACC-SMOKE`, AAPL; the UI fills
    `settlCurrency` from the instrument, USD for AAPL). No mismatch.
  - T-16 test-setup fixes: `ReplayHarnessIntegrationTest` keeps `account_limit` when it truncates the
    shared database (as it keeps `instrument` and `account`); `EventMetadataIntegrationTest`'s
    ten-integer-digit order gets an account with limits large enough for it. No rule was weakened.
  - Verify-stage fix (reviewer finding 1): `openExposure` refreshes the `AccountLimit` after taking the
    row lock, because rule 1's unlocked read had put it in the persistence context and the locking query
    returned that instance unchanged. The design's "re-reads the limit" now holds;
    `PreTradeLimitServiceTest#openExposureLocksLimitRowBeforeSumming` checks lock → refresh → sum.
