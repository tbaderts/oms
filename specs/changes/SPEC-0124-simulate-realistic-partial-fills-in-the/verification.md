# Verification — SPEC-0124: Simulate realistic partial fills in the exchange simulator

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

All the tests below ran and passed in the latest `spec verify` (`./gradlew check`: 27 test classes,
164 tests, 0 failures, 0 skipped). The reports are in
`oms-exchange-simulator/build/test-results/test/`, and the log is
`evidence/oms-exchange-simulator-1.log`.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Random model: 1 to max-fills fills, each positive, summing to the quantity, all but the last round lots, leaves 0 at the end | `RandomFillPlannerTest#quantitiesAreRoundLotsAndSumToTheOrder` (1000, 250, 1234.5, 100 and 199, 200 seeded plans each); `ExchangeEngineRandomFillTest#marketOrderFillsCompletelyInRoundLots` (through the engine: the sum, round lots, and leaves 0 on exactly each order's last fill) | PASS |
| AC-2 | 500 orders of 1000: at least 10 % single fills, at least 10 % multiple fills, at least 3 distinct counts | `RandomFillPlannerTest#mixOfSingleAndMultipleFills` (seed 42) | PASS |
| AC-3 | An order below one round lot fills once | `RandomFillPlannerTest#oddLotFillsOnce` (50, 0.5 and 99.99999999) | PASS |
| AC-4 | Within N ticks, on the tick grid, never through a buy or sell limit | `RandomFillPlannerTest#marketPricesStayWithinTicksOnTheGrid`, `#offGridReferenceIsRoundedToTheTick`, `#pricesStayOnTheGridAcrossTheOneDollarTickBoundary`, `#buyLimitIsNeverExceeded`, `#sellLimitIsNeverUndercut`, `#priceIsNeverBelowOneTick`; `OrderEvaluatorTest#acceptedOrderCarriesItsLimitAndSide` | PASS |
| AC-5 | Gaps between consecutive fills within 100–400 ms (+200 ms tolerance) | `ExchangeEngineRandomFillTest#gapsBetweenFillsAreWithinTheConfiguredDelays` (the real engine, `nanoTime` per fill; a guard requires at least 3 fills) | PASS |
| AC-6 | Same seed, same fills on fresh engines | `ExchangeEngineRandomFillTest#sameSeedSameFills` (20 mixed orders; a guard requires more than 20 fills); `RandomFillPlannerTest#sameSeedSamePlans` | PASS |
| AC-7 | A cancel mid-plan stops the fills; a replace that lowers the quantity never overfills | `ExchangeEngineRandomFillTest#cancelMidPlanStopsFurtherFills`, `#replaceMidPlanNeverOverfills` | PASS |
| AC-8 | Fixed model unchanged: 33/33/34 at the reference; existing tests pass | `FixedFillPlannerTest#threeSlicesAtReference`. The existing `ExchangeEngineTest` (20), `ExchangeEngineReplaceTest` (5), `FillSlicerTest` (11) and `ExchangeSimulatorKafkaIntegrationTest` (7) all pass, with no existing test method changed. | PASS |
| AC-9 | An invalid setting or an unknown model fails startup, naming the setting | `SimulatorPropertiesTest#rejectsInvalidRandomFillSettings`, `#rejectsInvalidRandomFillSettingsAtBinding`, `#rejectsUnknownFillModel` (through Spring's `Binder`, as startup binds) | PASS |
| AC-10 | Compose renders `SIMULATOR_FILL_MODEL=random` | `FillModelConfigTest#composeDefaultsTheSimulatorToRandom`, `#applicationDefaultsToFixed`. Also observed: `docker compose config exchange-simulator` renders `SIMULATOR_FILL_MODEL: random`. | PASS |

## Goal Assessment

The Goal: the simulator always created exactly one fill per order. Multiple fills would be more
realistic and more useful for testing. They need not happen on every order, can be somewhat random,
and should mimic a stock exchange.

**Met.** On the compose stack, which is where the requester tests, the simulator now defaults to the
`random` model:
- marketable orders fill in a varying number of executions;
- the executions are round lots;
- prices fall a few ticks around the reference and never go through a limit;
- the gaps between executions are irregular;
- small orders fill in a single print, so not every order has several fills (about 17 % of
  1,000-share orders fill once).

That covers multiple fills, "not for every order", "a bit random" and "mimic a stock exchange". The
new behaviour exercises:
- `avgPx` over differing prices;
- PARTIALLY_FILLED states that last;
- cancels and replaces that arrive between fills.

**Deliberately left out (in the proposal's scope):**
- an order book, so resting limit orders still never fill later;
- IOC partial fills;
- prices that move one way through a book.

`fixed` stays the application default, so the tests and the JUnit load suite keep exact fill counts.
A load-suite run on compose must set `SIMULATOR_FILL_MODEL=fixed`. The exchange-simulator page, the
README and the comment in `docker-compose.yml` say so.

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | no contract touched |
| P-02 | Specification before code, generated models only | PASS | proposal and design written before the code; the generated `ExecutionCreateCmd` is used unchanged |
| P-03 | Never edit generated code | PASS | no generated code edited |
| P-04 | Contracts evolve compatibly | N/A | no contract change |
| P-05 | Every state change is recorded in the event log | N/A | the simulator has no event log; oms-core records each fill as before |
| P-06 | Kafka only through the transactional outbox | N/A | the outbox is oms-core's; the simulator's `CommandGateway` publishing is unchanged |
| P-07 | Schema changes through new Liquibase changesets | N/A | no database |
| P-08 | Concurrency and idempotency are explicit | PASS | plans and the random generator stay on the single engine thread; execIds stay deterministic per fill number, so oms-core still deduplicates on `(orderId, execId)`; a redelivered UNACK is still ignored (`ExchangeEngineTest#redeliveredUnack_andOmsOwnUpdates_sendNothing` passes) |
| P-09 | Commands and queries stay separate | N/A | no API |
| P-10 | State transitions go through the state machine and task pipeline | N/A | no OMS state transition changes |
| P-11 | Layering and conventions | PASS | the planners are in `engine/`; the settings are nested records in `config/SimulatorProperties`, following `PriceCollar` |
| P-12 | Jackson 3 only | N/A | no JSON handling |
| P-13 | Errors and validation follow the framework specs | PASS | an invalid setting fails binding with a message naming the property (`SimulatorPropertiesTest`) |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | every AC has a passing test, written and seen failing before its implementation (T-1 to T-6 and the review fix) |
| P-15 | Observability | PASS | new log line `Planned {} fills for order {}`, with orderId in the MDC; the per-fill log and the execution counter are unchanged |
| P-16 | Security | PASS | no secrets; the settings come from environment variables |
| P-17 | Simplicity and dependencies | PASS | no new dependency; the R10 warning on `docker-compose.yml` is covered by the design decision "fixed stays the application default; compose defaults to random" |
| P-18 | Modules build standalone | PASS | `./gradlew check` passes on oms-exchange-simulator on its own |
| P-19 | Documentation follows behaviour | PASS | updated: `exchange-simulation.md`, FR-028, the new FR-058, the FR index, UC-012, `context/exchange-simulator.md`, `tools/mission-control.md` and the README; okf-check and docs-check report 0 errors |

## Independent Review

The spec-reviewer agent's verdict was MET, with every AC proven and no goal gap. It raised three
minor findings:

1. **Prices across 1.00 could leave the cent grid.** A reference just below 1.00, moved up a few
   ticks, could print at 1.0001.
   - **Fixed** test-first, after reopening implement. `RandomFillPlanner` now rounds a price that
     crosses into a larger tick to that tick.
   - The new test is `RandomFillPlannerTest#pricesStayOnTheGridAcrossTheOneDollarTickBoundary`. It
     uses the references 0.9999, 0.9998, 1.00 and 1.01 and checks every price with
     `LimitPriceRules.tickViolation`.
   - The change is recorded in design.md (Alternatives & Decisions) and in the tasks.md Notes.
2. **The fixed model's timing with a delay changed.** With `fill-delay` above 0, executions are now
   chained instead of scheduled at absolute offsets.
   - **Accepted** and recorded in design.md, under "Changed during implementation".
   - Quantities, prices, order and the zero-delay behaviour are unchanged, and the existing tests
     pass unchanged.
3. **verification.md was not yet filled in.** This was true during the verify stage. **Resolved**
   by this document.

## Automated Evidence

From `evidence/last-run.json`:

| | |
|---|---|
| Ran at | 2026-12-14T15:35:21Z, after the last code change |
| Result | pass |
| Module | oms-exchange-simulator |
| Command | `./gradlew check`, exit 0 after 123 s |
| Log | `evidence/oms-exchange-simulator-1.log` |
| Policy check | PASS, with one R10 warning on `docker-compose.yml` that the design records |

The knowledge-base checks were also run: `node tools/okf-check/okf-check.mjs oms-knowledge-base` and
`tools/docs-check` both report 0 errors.

## Follow-ups

- **Raising the quantity mid-plan.** A replace that raises the quantity while executions are still
  running leaves the extra quantity resting once the plan ends. The fixed model behaves the same;
  it is documented as a limitation.
- **Possible later work** in the simulator:
  - IOC orders filling partly and cancelling the rest;
  - prices that move one way through a book.

## Verdict

Verdict: GOAL MET
