# Tasks — SPEC-0138: Fetch reference price outside the database transaction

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

- [x] **T-1** Integration tests first: new `ReferencePriceOutsideTransactionIntegrationTest` (pool of 1, stub off, own `HttpServer` price service, threshold 2, open 2 s) with the AC-1, AC-2, AC-4, AC-5 and AC-6 tests; run on today's code and record what fails (AC-1, AC-2, AC-4, AC-5, AC-6)
  - files: oms-core/src/test/java/org/example/oms/integration/ReferencePriceOutsideTransactionIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.ReferencePriceOutsideTransactionIntegrationTest'` fails on today's code for AC-1, AC-2 and AC-4 (failures recorded in Notes)
- [x] **T-2** Circuit breaker: `CircuitBreakingReferencePriceSourceTest` first (opens after the threshold, refuses without a call, successful trial closes, failed trial reopens, callers during the trial refused, no quote is not a failure, threshold 0 means no breaker, gauge), then `CircuitBreakingReferencePriceSource`, the settings and the wiring in `PriceServiceConfig` (AC-4, AC-5, AC-6)
  - files: oms-core/src/main/java/org/example/oms/service/limits/CircuitBreakingReferencePriceSource.java, oms-core/src/main/java/org/example/oms/config/PriceServiceConfig.java, oms-core/src/main/resources/application.yml, oms-core/src/test/java/org/example/oms/service/limits/CircuitBreakingReferencePriceSourceTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.limits.CircuitBreakingReferencePriceSourceTest'` passes
- [x] **T-3** Prefetch: `ReferencePricePrefetchTest`, `PreTradeLimitServiceTest#checkPriceUsesThePrefetchedPrice` and `CommandDispatcherTest#preparesBeforeTheTransactionAndClosesAfter` first, then `BeforeTransaction`, `PrefetchedReferencePrice`, `ReferencePricePrefetch`, `PreTradeLimitService.checkPrice` and the dispatcher's scope; existing dispatcher constructions pass `BeforeTransaction.NONE` (AC-1, AC-2, AC-3)
  - files: oms-core/src/main/java/org/example/oms/service/command/BeforeTransaction.java, oms-core/src/main/java/org/example/oms/service/command/CommandDispatcher.java, oms-core/src/main/java/org/example/oms/service/limits/PrefetchedReferencePrice.java, oms-core/src/main/java/org/example/oms/service/limits/ReferencePricePrefetch.java, oms-core/src/main/java/org/example/oms/service/limits/PreTradeLimitService.java, oms-core/src/test/java/org/example/oms/service/limits/ReferencePricePrefetchTest.java, oms-core/src/test/java/org/example/oms/service/limits/PreTradeLimitServiceTest.java, oms-core/src/test/java/org/example/oms/service/command/CommandDispatcherTest.java, oms-core/src/test/java/org/example/oms/config/CommandListenerTest.java, oms-core/src/test/java/org/example/oms/api/CommandControllerWebMvcTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.limits.*' --tests 'org.example.oms.service.command.CommandDispatcherTest' --tests 'org.example.oms.config.CommandListenerTest' --tests 'org.example.oms.api.CommandControllerWebMvcTest'` passes
- [x] **T-4** One price call per MARKET create, none otherwise, with the stub: `PreTradeLimitIntegrationTest#marketCreateAsksForItsPriceOnce`, `#limitCreateAsksForNoPrice`; then the new integration class passes (AC-1 … AC-6)
  - files: oms-core/src/test/java/org/example/oms/integration/PreTradeLimitIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.PreTradeLimitIntegrationTest' --tests 'org.example.oms.integration.ReferencePriceOutsideTransactionIntegrationTest' --tests 'org.example.oms.integration.PreTradeLimitPriceServiceIntegrationTest'` passes
- [x] **T-5** Dashboard, knowledge base and README: the circuit gauge as a second query of the OMS Overview panel of missing-data refusals (`DashboardMetricCoverageTest`, SPEC-0133); FR-057, price-service context, transaction pattern (no outside call in a transaction), observability runbook (circuit open), README (two variables), `log.md` (R-3 closed) (AC-4)
  - files: oms-core/grafana/dashboards/oms-overview.json, oms-knowledge-base/capabilities/functional-requirements/FR-057-enforce-pre-trade-limits.md, oms-knowledge-base/architecture/context/price-service.md, oms-knowledge-base/architecture/patterns/transaction-handling.md, oms-knowledge-base/infrastructure/observability.md, oms-core/README.md, oms-knowledge-base/log.md
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.DashboardMetricCoverageTest'` passes; `node tools/okf-check/okf-check.mjs oms-knowledge-base`, `node tools/okf-check/check-kb-refs.mjs .` and `node tools/docs-check/docs-check.mjs --root .` report no errors
- [x] **T-7** Review fixes (D8): tests first, `CircuitBreakingReferencePriceSourceTest#anExceptionCountsAsAFailure` and `#anErrorInTheTrialReopens`, `ReferencePricePrefetchTest#anExceptionIsAnUnavailablePrice`, `PreTradeLimitServiceTest#nestedBindingRestoresTheOuterOne`; then the breaker's exception handling and the prefetch's (AC-4, AC-5)
  - files: oms-core/src/main/java/org/example/oms/service/limits/CircuitBreakingReferencePriceSource.java, oms-core/src/main/java/org/example/oms/service/limits/ReferencePricePrefetch.java, oms-core/src/test/java/org/example/oms/service/limits/CircuitBreakingReferencePriceSourceTest.java, oms-core/src/test/java/org/example/oms/service/limits/ReferencePricePrefetchTest.java, oms-core/src/test/java/org/example/oms/service/limits/PreTradeLimitServiceTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.limits.*'` passes
- [x] **T-6** Full verification (AC-7)
  - files: none
  - verify: `node specs/tools/spec.mjs verify SPEC-0138` exits 0

## Notes

T-1 is written first and run against today's code.

T-1, seen failing on today's code (2026-12-17, 5 of 5):
- `restMarketCreateHoldsNoConnectionWhileItWaitsForItsPrice`: the fill took 2.09 s (it waited for the connection the create held while waiting for its price).
- `kafkaMarketCreateHoldsNoConnectionWhileItWaitsForItsPrice`: the fill took 2.14 s.
- `circuitOpensAndRefusesWithoutACall`: the third create still called the price service.
- `circuitClosesAfterASuccessfulTrial`, `noQuoteNeverOpensTheCircuit`: no circuit gauge.

T-2, T-3: the new unit tests were written with their classes in one step; before the classes existed they were red only as a compile failure, as with SPEC-0137. T-2: `CircuitBreakingReferencePriceSourceTest` 8/8 (an extra test `aSuccessResetsTheCount`). `PriceServiceReferencePriceSourceTest` builds the client through the config with threshold 0 (no breaker), so it still tests the client alone. T-3: `ReferencePricePrefetchTest` 3/3, `PreTradeLimitServiceTest` 10/10, `CommandDispatcherTest` 36/36, `CommandListenerTest` 47/47, `CommandControllerWebMvcTest` 27/27.

T-4 (2026-12-17): `PreTradeLimitIntegrationTest` 13/13, `ReferencePriceOutsideTransactionIntegrationTest` 5/5 (all five failed in T-1), `PreTradeLimitPriceServiceIntegrationTest` 2/2.

Design reopened at T-5 (2026-12-17): the new gauge failed `DashboardMetricCoverageTest` (SPEC-0133), and the design had no dashboard change. The design now adds the gauge to the OMS Overview panel of missing-data refusals, and T-5 includes the dashboard file.

Design reopened again after the independent review (2026-12-17); D8–D10 added, T-7 inserted before the full verification. T-7 seen failing first: `anExceptionCountsAsAFailure` (gauge 0, not 1), `anErrorInTheTrialReopens` (circuit stuck in its trial: unavailable after the next period), `anExceptionIsAnUnavailablePrice` (the exception escaped). `nestedBindingRestoresTheOuterOne` passed already (coverage). After the fix the `service.limits` tests are 42/42.
