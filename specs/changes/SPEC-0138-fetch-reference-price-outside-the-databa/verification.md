# Verification — SPEC-0138: Fetch reference price outside the database transaction

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

All tests named here ran and passed in the `spec verify` run of 2026-12-17 15:17 UTC
(`evidence/oms-core-1.log`; JUnit XML in `oms-core/build/test-results/{test,integrationTest}`).

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | REST MARKET create waiting 2 s for its price holds no connection: a fill on a pool of 1 answers within 1 s; the create is accepted with `referencePx` 170 | `ReferencePriceOutsideTransactionIntegrationTest#restMarketCreateHoldsNoConnectionWhileItWaitsForItsPrice`; `CommandDispatcherTest#preparesBeforeTheTransactionAndClosesAfter` (prepare before the transaction begins, scope closed after it and the log row). Failed on the old code: the fill took 2.09 s (tasks.md, T-1) | PASS |
| AC-2 | Same over Kafka | `ReferencePriceOutsideTransactionIntegrationTest#kafkaMarketCreateHoldsNoConnectionWhileItWaitsForItsPrice`. Failed on the old code: 2.14 s | PASS |
| AC-3 | Exactly one price call per MARKET create, none for priced creates or other commands | `PreTradeLimitIntegrationTest#marketCreateAsksForItsPriceOnce` (accepted and refused), `#limitCreateAsksForNoPrice` (LIMIT, STOP, STOP_LIMIT, accept), `#marketOrderValuedAtQuoteLastAndLimitOrderDoesNotAskPriceService` (unchanged, 4 creates → 4 calls); `ReferencePricePrefetchTest` (4); `PreTradeLimitServiceTest#checkPriceUsesThePrefetchedPrice`, `#nestedBindingRestoresTheOuterOne` | PASS |
| AC-4 | After the threshold, the circuit opens: refused within 200 ms with the unavailable message, refusal counted, no request, WARN, gauge 1 | `ReferencePriceOutsideTransactionIntegrationTest#circuitOpensAndRefusesWithoutACall` (threshold 2); `CircuitBreakingReferencePriceSourceTest#opensAfterTheThreshold`, `#refusesWithoutACallWhileOpen`, `#aSuccessResetsTheCount`, `#anExceptionCountsAsAFailure`, `#noThresholdNoBreaker`. Failed on the old code: the third create still called the service | PASS |
| AC-5 | After the period, one trial: success closes (INFO, gauge 0), failure reopens | `ReferencePriceOutsideTransactionIntegrationTest#circuitClosesAfterASuccessfulTrial`; `CircuitBreakingReferencePriceSourceTest#successfulTrialCloses`, `#failedTrialReopens`, `#callersDuringTheTrialAreRefused`, `#anErrorInTheTrialReopens` | PASS |
| AC-6 | "No quote" (404) never opens the circuit | `ReferencePriceOutsideTransactionIntegrationTest#noQuoteNeverOpensTheCircuit` (threshold + 1 creates, all reach the server, gauge 0); `CircuitBreakingReferencePriceSourceTest#noQuoteIsNotAFailure` | PASS |
| AC-7 | Existing pre-trade tests pass unchanged | `PreTradeLimitIntegrationTest` (11 existing of 13, unchanged), `PreTradeLimitPriceServiceIntegrationTest` (2), `PreTradeLimitConcurrencyIntegrationTest` (1), `PreTradeLimitKafkaIntegrationTest` (1), `PreTradeLimitRulesTest` (10), `PreTradeLimitServiceTest` (existing 9 unchanged). `PriceServiceReferencePriceSourceTest` (7): assertions unchanged; it builds the client through the config with threshold 0 (no breaker) because the bean now returns the breaker. Whole suite: 1,285 unit tests (4 skipped, as before) and 548 integration tests, 0 failures | PASS |

## Goal Assessment

The goal: a slow price service no longer holds a database connection; the price is fetched before
the create transaction or cached; a circuit opens after repeated failures; a separate connection
budget is to be considered.

- **No connection held while waiting.** Proven end to end over REST and Kafka with a pool of one
  (AC-1, AC-2), and the tests failed on the old code.
- **Fetched before the transaction.** Every create goes through `CommandDispatcher`, which runs
  `BeforeTransaction` before the transaction begins. The reviewer confirmed that no other path
  reaches the price call: placement and replace make none, and no `dispatch` caller has a
  transaction of its own.
- **Circuit breaker.** It opens, refuses at once, and closes or reopens after one trial (AC-4,
  AC-5). "No quote" does not open it (AC-6).
- **Left out on purpose** (proposal):
  - the cache, which the goal offers only as an alternative;
  - the separate connection budget: considered, and deferred in D7 with a reason.
- **Accepted side effects** (design):
  - D9: the prefetch runs before deduplication and validation, so a resent or invalid MARKET create
    also asks for its price.
  - D10: `checkPrice` falls back to an in-transaction call only when nothing was bound.

The requester would agree that the goal is met: the hazard R-3 names, a connection held across an
HTTP call, is gone for every create path.

## Policy Review

Reviewed against the diff since the merge base dd5bbc0 (oms-core and oms-knowledge-base). The
working tree also holds the uncommitted SPEC-0137 change; only SPEC-0138's additions are judged
here.

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract touched |
| P-02 | Specification before code, generated models only | PASS | Uses the generated `cmd.OrderCreateCmd`, `cmd.Order` and `cmd.OrdType`; no hand-written model |
| P-03 | Never edit generated code | PASS | Nothing under `build/generated` changed |
| P-04 | Contracts evolve compatibly | N/A | No API or Avro change; the refusal message is unchanged |
| P-05 | Every state change is recorded in the event log | N/A | No new state change; refusals are logged as before |
| P-06 | Kafka only through the transactional outbox | N/A | No publishing added |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change |
| P-08 | Concurrency and idempotency are explicit | PASS | The breaker's state is one `AtomicReference<State>`: open by atomic update (one WARN), trial by CAS on the state that was read, trial outcome decided in `finally` (D8). The binding is a ThreadLocal, closed in try-with-resources around the whole dispatch, and nested binds restore the outer one. Reviewed twice by the spec-reviewer |
| P-09 | Commands and queries stay separate | N/A | Command path only |
| P-10 | State transitions go through the state machine and task pipeline | PASS | Same rule `reference-price-available` in `OrderRules`; only where the price comes from changed |
| P-11 | Layering and conventions | PASS | Hook in `service.command`; prefetch, binding and breaker in `service.limits` (depends on `service.command`, not the other way round); wiring in `config.PriceServiceConfig`; settings under `oms.pre-trade.price-service.circuit` |
| P-12 | Jackson 3 only | N/A | No JSON code |
| P-13 | Errors and validation follow the framework specs | PASS | Fail closed unchanged; an exception from the client is now refused as unavailable and logged REFUSED (D8), not failing before the transaction with no row |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | T-1 integration tests failed 5 of 5 on the old code; T-7 tests failed 3 of 4 before the fix (the fourth is coverage); every AC above has a passing test |
| P-15 | Observability | PASS | WARN on opening and on a failed trial, INFO on closing; gauge `oms.pretrade.price_service.circuit_open` on the OMS Overview panel 19 (`DashboardMetricCoverageTest` 3/3); runbook under `oms-pretrade-config-refusals` |
| P-16 | Security | N/A | No security-relevant change |
| P-17 | Simplicity and dependencies | PASS | No new dependency (D4); one interface, four small classes |
| P-18 | Modules build standalone | PASS | oms-core `check` passed in the verify run |
| P-19 | Documentation follows behaviour | PASS | FR-057, `architecture/context/price-service.md`, `architecture/patterns/transaction-handling.md`, `infrastructure/observability.md`, `oms-core/README.md`, `log.md`; okf-check 0 errors, check-kb-refs 0 findings, docs-check 0 errors |

## Independent Review

The spec-reviewer agent ran read-only, without Gradle or Docker. Its verdict was MET in both rounds.

Round 1 had six minor findings:
1. An `Error` during the trial left the circuit in its trial state for good. **Fixed** (D8, T-7):
   `trial()` decides in `finally`. Test: `#anErrorInTheTrialReopens`.
2. A `RuntimeException` from the client was not counted, and escaped before the transaction with no
   FAILED row. **Fixed** (D8, T-7):
   - the breaker counts it and rethrows it;
   - the prefetch binds `unavailable()` with a WARN line.

   Tests: `#anExceptionCountsAsAFailure`, `ReferencePricePrefetchTest#anExceptionIsAnUnavailablePrice`.
3. The prefetch runs before deduplication and validation. **Accepted** (D9): one bounded call with no
   connection held, immediate while the circuit is open. Checking first would need the database
   before the transaction.
4. The in-transaction fallback could hide a regression silently. **Accepted** (D10): every create
   goes through the dispatcher, and the AC-3 count tests fail if the fallback is taken.
5. Test gaps:
   - nested binding: **fixed** (`#nestedBindingRestoresTheOuterOne`);
   - WARN/INFO level not asserted, only the text: **accepted**, the text is unique to the level that
     logs it;
   - test order dependence after a failure in the circuit test: **accepted**, it only makes
     failures noisier.
6. `verification.md` not yet written. **Fixed** by this document.

Round 2 checked the fixes and found no new defect. One minor point remains: `#anErrorInTheTrialReopens`
proves the circuit is not stuck in its trial state, but not that it reopened rather than closed. The
reopen after a failed trial is proven by `#failedTrialReopens`. This is listed under Follow-ups.

## Automated Evidence

`evidence/last-run.json`: `spec verify SPEC-0138` ran at 2026-12-17 15:17:57 UTC and passed.
- Policy check (changes since main, merge base dd5bbc0e): PASS.
- oms-core `gradlew.bat check` exited 0 (`evidence/oms-core-1.log`): 1,285 unit tests (4 skipped)
  and 548 integration tests, 0 failures, 0 errors.
- The oms-knowledge-base checks all exited 0 (`evidence/oms-knowledge-base-1.log` to `-5.log`).

## Follow-ups

- Strengthen `CircuitBreakingReferencePriceSourceTest#anErrorInTheTrialReopens`. After the `Error`,
  assert gauge 1 and no call before the next period (reviewer, round 2; minor).
- Optional: log at DEBUG when `checkPrice` falls back to an in-transaction call (D10).
- Separate connection budget for REST and Kafka, deferred (D7). Reconsider only if pool waits show
  up under load.

## Verdict

Verdict: GOAL MET
