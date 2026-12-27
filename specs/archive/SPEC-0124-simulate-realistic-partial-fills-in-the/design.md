# Design — SPEC-0124: Simulate realistic partial fills in the exchange simulator

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

Today, all of the simulator's trading happens on one engine thread in
`oms-exchange-simulator/src/main/java/org/example/simulator/engine/ExchangeEngine.java`:

- **`newOrder`** asks `OrderEvaluator.evaluate` for an `Evaluation`, which says whether the order is
  accepted and marketable, and gives a `fillPrice`. That price is always the reference price.
- **`scheduleFills(order, price)`** asks `FillSlicer.slice(leavesQty, fillSlices)` for equal slices:
  - with `fillDelay` = 0 it calls `fill(...)` for each slice inline;
  - otherwise it schedules slice *i* at `fillDelay × i` on the engine's
    `ScheduledExecutorService`.
- **`fill(order, scheduledQty, price)`** skips a done order and clips the quantity to `leavesQty`,
  which a replace may have lowered (SPEC-0023). It then updates cumQty and leavesQty, derives the
  execId from the fill number (`ExecIds.of(orderId, transactTime, n)`), and calls
  `CommandSink.fill(...)`.
- **A cancel request mid-slicing** marks the order `done`, so the remaining scheduled slices do
  nothing. `ExchangeEngineTest#cancelRequestDuringSlicing_cancelsOnlyTheRemainder` covers this.
- **Configuration** lives in `config/SimulatorProperties.java`, a `@ConfigurationProperties`
  record. Nested records with defaults applied in the compact constructor (`PriceCollar`,
  `PriceService`) are the closest example for the new settings.
  - In `application.yml`, `fill-slices` comes from `${SIMULATOR_FILL_SLICES:1}` and `fill-delay`
    from `${SIMULATOR_FILL_DELAY:0ms}`.
  - `docker-compose.yml` passes the same two variables to the `exchange-simulator` service.
- **Tick sizes** come from `LimitPriceRules.tickFor(price)`: 0.01 at or above 1.00, and 0.0001
  below.
- **Testing a compose setting from a module test** has a precedent:
  `SchemaRegistrationConfigTest#composeTurnsItOnForTheSimulator` reads `../docker-compose.yml`
  with SnakeYAML.
- **The load suite** (`oms-core/.../load/LoadReport.invalidReasons`) expects exactly
  1 + `fill-slices` Kafka commands per FILLED order. This is why `fixed` stays the application
  default.

KB pages read:
- `capabilities/exchange-simulation.md`;
- `capabilities/functional-requirements/FR-028-slice-fills.md`;
- `architecture/context/exchange-simulator.md`;
- `tools/mission-control.md`;
- `specs/policies/architecture-policies.md`.

## Approach

A **fill plan** replaces the slice list. When a marketable order is accepted, the engine asks a
`FillPlanner` for the whole plan up front. The plan is a list of `PlannedFill(qty, price, gap)`,
where `gap` is the wait before that fill (0 for the first). Two implementations follow
`simulator.fill-model`:

- **`FixedFillPlanner`** gives today's behaviour. Its slices come from `FillSlicer.slice(qty,
  fillSlices)`, every price is the evaluation's `fillPrice`, the first gap is 0 and every later
  gap is `fillDelay`.
- **`RandomFillPlanner`** is the new, exchange-like model. It uses one
  `java.util.random.RandomGenerator`, a `java.util.Random` seeded from `seed` when one is set and
  unseeded otherwise. Only the engine thread uses it, so the sequence is deterministic for a seed
  and a given order sequence (AC-6).
  1. **Fill count.**
     - *Round lots:* `lots = floor(qty / roundLot)`.
     - *Smaller than one lot:* if `lots == 0` the plan is one fill of the whole quantity (AC-3).
     - *Otherwise:* `n = 1 + nextInt(min(maxFills, lots))`, uniform over `1..min(maxFills, lots)`.
       With the defaults (`maxFills` 6) a 1000-share order has n uniform over 1..6, so about 17 %
       of orders fill in one execution (AC-2). An order of exactly one lot always fills once.
  2. **Sizes.**
     - *Cut points:* choose `n − 1` distinct cut points uniformly from the interior lot boundaries
       `1 … lots−1`, then sort them.
     - *Fill sizes:* fill *i* gets `(cut_i − cut_{i−1}) × roundLot`. The last fill gets everything
       that remains, odd lot and fraction included.
     - *Result:* every fill but the last is a positive multiple of `roundLot`, and the fills sum to
       the quantity exactly (AC-1). Quantities carry scale 8, as `FillSlicer` does.
  3. **Prices.**
     - *Base and tick:* round the reference price to its tick (`LimitPriceRules.tickFor`, HALF_UP),
       giving the base.
     - *Price per fill:* `base + k × tick`, with `k` uniform in `[−priceTicks, +priceTicks]`.
     - *Limits:* a buy limit caps the price at the limit and a sell limit floors it there (AC-4).
       Limit prices are already on the tick grid, because `OrderEvaluator` rejects off-tick limits.
     - *Never zero:* the price is at least one tick.
  4. **Gaps.** The first gap is 0, so a marketable order still trades at once. Every later gap is
     uniform in `[minDelay, maxDelay]` milliseconds.

**Limit price on the evaluation.** `Evaluation` gains the order's limit price, `null` for a market
order, and the side (buy or sell). The planner then needs only the evaluation and the quantity.
`OrderEvaluator` already has both values.

**Execution chaining.** `ExchangeEngine.scheduleFills` becomes `executePlan(order, plan, i)`:
1. It executes fill *i* through the unchanged `fill(order, qty, price)`.
2. If fill *i+1*'s gap is 0, it executes that fill inline. Otherwise it schedules
   `executePlan(order, plan, i+1)` after the gap, wrapped in `withOrderContext` as today.
3. It stops once the order is `done`.

Chaining guarantees that two fills are at least `gap` apart, even if a scheduled task runs late
(AC-5). A cancel or a final OMS state sets `done`, so the chain ends (AC-7). A lowering replace is
clipped by `fill`'s existing `min(scheduledQty, leavesQty)` (AC-7). With the fixed model and a
delay of 0, every fill still runs inline in one engine task, so `flush()`-based tests are unchanged
(AC-8).

```mermaid
sequenceDiagram
    participant K as OrderMessageListener
    participant E as ExchangeEngine (engine thread)
    participant P as FillPlanner (fixed | random)
    participant S as CommandSink
    K->>E: onOrderMessage(UNACK)
    E->>E: evaluate → accepted, marketable, fillPrice, limit, buy
    E->>S: accept
    E->>P: plan(leavesQty, evaluation)
    P-->>E: [PlannedFill(qty, px, gap)…]
    E->>S: fill #1 (gap 0, inline)
    E-->>E: schedule fill #2 after gap₂
    E->>S: fill #2 … until plan ends or order done
```

| What Changes (proposal) | Where |
|---|---|
| `simulator.fill-model` fixed/random | `SimulatorProperties.fillModel` (enum `FillModel`), `application.yml` `fill-model: ${SIMULATOR_FILL_MODEL:fixed}` |
| Random count, round lots, ticks, gaps, seed | `engine/RandomFillPlanner`, settings `SimulatorProperties.RandomFills` |
| Fixed model unchanged | `engine/FixedFillPlanner` wraps `FillSlicer`, same price and delay |
| Compose defaults to random | `docker-compose.yml` `SIMULATOR_FILL_MODEL: ${SIMULATOR_FILL_MODEL:-random}` |
| Startup refuses invalid settings | compact constructors of `SimulatorProperties` / `RandomFills`; Spring's binder for an unknown enum value |
| Planner chosen at start | `FillPlanner.of(SimulatorProperties)`, called in the `ExchangeEngine` constructor |

**New settings.** All of them are under `simulator.random-fills`, with environment variables in
`application.yml`.

| Property | Env var | Default | Validation |
|---|---|---|---|
| `max-fills` | `SIMULATOR_MAX_FILLS` | 6 | ≥ 1 |
| `round-lot` | `SIMULATOR_ROUND_LOT` | 100 | ≥ 1 |
| `min-delay` | `SIMULATOR_FILL_DELAY_MIN` | 50ms | ≥ 0 |
| `max-delay` | `SIMULATOR_FILL_DELAY_MAX` | 500ms | ≥ min-delay |
| `price-ticks` | `SIMULATOR_PRICE_TICKS` | 2 | ≥ 0 |
| `seed` | `SIMULATOR_FILL_SEED` | unset (unseeded) | any long |

`application.yml` writes `seed: ${SIMULATOR_FILL_SEED:}`. An empty value binds to null for a `Long`
component.

## Contract Changes

None. The simulator sends more `ExecutionCreateCmd` commands in the existing Avro format on the
existing `commands` topic. No OpenAPI or Avro file changes.

## Data & Persistence

None. The simulator keeps its state in memory only and has no database.

## Events & Messaging

There are no new messages or topics. Per order, the simulator sends 1 to `max-fills` fills instead of
`fill-slices` fills. Properties that still hold:

- **Order.** Commands still go out in order on the engine thread, keyed by order, as today. The
  accept always precedes the first fill.
- **Idempotency.** Each fill keeps a deterministic execId, `ExecIds.of(orderId, transactTime, n)`,
  so a redelivery is deduplicated by oms-core on `(orderId, execId)` as today. A redelivered UNACK
  is still ignored, because the order is known (unchanged).
- **Restarts.** After a simulator restart, unfinished plans are lost, the same as unfinished slices
  today.

## Domain, State & Orchestration

None in the OMS. The simulator has no state machine. The OMS state machine already handles LIVE →
PARTIALLY_FILLED → FILLED with any number of executions. The changes in the simulator are:

- **Validation (P-13).** Invalid settings fail startup with an `IllegalArgumentException`, which
  Spring reports as a binding failure naming the property. The messages are:
  - `simulator.random-fills.max-fills must be at least 1`;
  - `simulator.random-fills.round-lot must be at least 1`;
  - `simulator.random-fills.min-delay must not be negative`;
  - `simulator.random-fills.max-delay must be at least min-delay`;
  - `simulator.random-fills.price-ticks must not be negative`.
- **Unknown fill model.** Spring's binder fails on an unknown `fill-model` value with a
  `BindException` naming `simulator.fill-model`.
- **Messages and side effects.** No message validation changes. Order evaluation (reject, IOC,
  collar) is unchanged, apart from the two extra fields on `Evaluation`.

## Alternatives & Decisions

- **Plan the whole order up front, then chain the fills.**
  - *Rejected:* drawing each next fill lazily at fill time. That gives the same randomness, but the
    plan could not be unit-tested without the engine, and reproducibility would depend on how
    cancels interleave.
  - *Rejected:* scheduling every fill at an absolute offset, as fixed slicing does today. A late
    task could then shrink a gap below `min-delay`, so AC-5 would be flaky.
- **Prices are a random offset in ±N ticks of the reference, clamped to the limit.**
  - *Rejected:* a directional walk-the-book model, where a buy steps up a level per fill. It is
    more realistic for large sweeps, but needs a depth model and is deferred (proposal, open
    question 4).
  - *Rejected:* fills at the reference only. That leaves `avgPx` trivial, which is a large part of
    why multiple fills are useful.
- **The fill count is uniform over 1..min(maxFills, lots).**
  - *Rejected:* a geometric or Poisson distribution. It is marginally more realistic, but needs an
    extra tuning parameter. Uniform is simple, meets AC-2 with margin (about 17 % single fills) and
    is easy to reason about.
- **`fixed` stays the application default; compose defaults to `random`.** The tests and the load
  suite's fill-count check stay exact.
  - *Rejected:* `random` everywhere. It would break the load suite's validity check, which lives
    in oms-core.
- **The planner is chosen once, from properties, in the engine constructor** (`FillPlanner.of`).
  - *Rejected:* a Spring bean per model selected by `@ConditionalOnProperty`. The engine tests
    build the engine with `new`, and the choice is a pure function of the properties.
- **Use `java.util.Random`, not `SecureRandom` or `SplittableRandom`.** It can be seeded, it is
  deterministic, and only the engine thread uses it. This is a simulator, not cryptography.
- **Changed during implementation: prices across the 1.00 tick boundary.** The independent review
  (verify stage) found a bug. A reference just below 1.00, which has a 0.0001 tick, moved up by a few
  ticks could print at 1.0001. That is off the cent grid that applies at 1.00 and above, which breaks
  AC-4.
  - *Fix:* `RandomFillPlanner` now rounds a price that crosses into a larger tick to that tick.
  - *Test:* `RandomFillPlannerTest#pricesStayOnTheGridAcrossTheOneDollarTickBoundary`.
- **Changed during implementation: fixed-model timing with a delay.** Fixed-model plans run through the
  same chained execution as random ones. With `fill-delay` above zero, the first slice now trades
  inline instead of being scheduled at 0 ms, and each later slice is scheduled `fill-delay` after the
  previous one, not at an absolute `fill-delay × i`.
  - *Unchanged:* quantities, prices and order, and the delay-0 behaviour (all inline). The existing
    tests pass unchanged.
  - *Why kept:* one execution path is simpler than two, and the change only removes timing drift.
- **Dependencies:** none new (P-17). The `java.util` and SnakeYAML used in tests are already on
  the classpath.

## Risks & Mitigations

- **A replace that raises the quantity mid-plan leaves the order with open quantity after the
  plan ends.** This is the same as fixed slicing today: the plan is sized at acceptance. The order
  rests with the remainder, as a non-marketable order does, and can still be cancelled. This is out
  of scope and recorded in the simulator README's limitations.
- **Load-suite runs against the compose stack become invalid unless `SIMULATOR_FILL_MODEL=fixed`
  is set.** The mission-control page and the simulator README say so.
  `LoadReport.invalidReasons` already names a fill-slice mismatch as the likely cause.
- **Timing-based tests could be flaky (AC-5, AC-7).** The gaps are asserted as a lower bound
  exactly, and as an upper bound with 200 ms tolerance. The cancel test uses gaps of 300 ms or
  more and a seed whose first plan has more than one fill. A guard assertion makes a
  seed-dependent precondition fail loudly instead of passing vacuously.
- **The reference price may not be on the tick grid** (the price service returns, for example,
  170.1234). The random planner rounds the base to the tick. The fixed model keeps the raw
  reference, as today (AC-8).
- **Memory.** A plan lives only in the scheduled closures of an open order. It is bounded by
  `max-fills` per order, and `maxTrackedOrders` still bounds the order map.

## Test Strategy

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit | `RandomFillPlannerTest#quantitiesAreRoundLotsAndSumToTheOrder` | over many seeded plans for 1000, 250 and 1234.5: 1 ≤ n ≤ maxFills, each qty > 0, Σ = qty, all but last are multiples of 100 |
| AC-1 | unit | `ExchangeEngineRandomFillTest#marketOrderFillsCompletelyInRoundLots` | through the engine: fills sum to orderQty, all but the last are round lots, the last fill's leaves is 0 |
| AC-2 | unit | `RandomFillPlannerTest#mixOfSingleAndMultipleFills` | 500 plans of 1000 with a seed: ≥ 10 % one fill, ≥ 10 % more than one, ≥ 3 distinct counts |
| AC-3 | unit | `RandomFillPlannerTest#oddLotFillsOnce` | 50 and 0.5 give exactly one fill of the whole quantity |
| AC-4 | unit | `RandomFillPlannerTest#marketPricesStayWithinTicksOnTheGrid`, `#buyLimitIsNeverExceeded`, `#sellLimitIsNeverUndercut` | \|px − base\| ≤ N × tick, px divisible by the tick; buy px ≤ limit; sell px ≥ limit |
| AC-5 | unit | `ExchangeEngineRandomFillTest#gapsBetweenFillsAreWithinTheConfiguredDelays` | recorded fill times: gap ≥ 100 ms and ≤ 400 + 200 ms |
| AC-6 | unit | `ExchangeEngineRandomFillTest#sameSeedSameFills` | two fresh engines with seed 42 and the same 20 orders give identical (lastQty, lastPx) sequences |
| AC-7 | unit | `ExchangeEngineRandomFillTest#cancelMidPlanStopsFurtherFills`, `#replaceMidPlanNeverOverfills` | after the cancel: CANCEL sent, no FILL after it; after lowering to 300: Σ fills ≤ 300 |
| AC-8 | unit | `FixedFillPlannerTest#threeSlicesAtReference` plus the existing `ExchangeEngineTest`, `FillSlicerTest` and `ExchangeEngineReplaceTest` unchanged | 33/33/34 at 170, gaps 0/d/d; existing suite green |
| AC-9 | unit | `SimulatorPropertiesTest#rejectsInvalidRandomFillSettings`, `#rejectsUnknownFillModel` | the record constructor throws, naming each setting; `Binder` binding of `fill-model: banana` throws, naming `simulator.fill-model` |
| AC-10 | unit | `FillModelConfigTest#composeDefaultsTheSimulatorToRandom`, `#applicationDefaultsToFixed` | the `exchange-simulator` environment in `../docker-compose.yml` has `SIMULATOR_FILL_MODEL: ${SIMULATOR_FILL_MODEL:-random}`; `application.yml` resolves `simulator.fill-model` to `fixed` with no variables set |

`RecordingSink` gains a list of fill times (`System.nanoTime()` per fill) for AC-5. Its `Sent`
record is unchanged. `TestProperties.of(...)` keeps its signature and passes the defaults for the
new components, so existing callers are untouched. A new overload takes `FillModel` and
`RandomFills`.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | no contract touched |
| P-02 | Specification before code, generated models only | comply | proposal and design before code; the generated `ExecutionCreateCmd` is used as is |
| P-03 | Never edit generated code | comply | no generated code edited |
| P-04 | Contracts evolve compatibly | n/a | no contract change |
| P-05 | Every state change is recorded in the event log | n/a | the simulator has no event log; oms-core records each fill as today |
| P-06 | Kafka only through the transactional outbox | n/a | the outbox is oms-core's; the simulator's existing `CommandGateway` publishing is unchanged |
| P-07 | Schema changes through new Liquibase changesets | n/a | no database |
| P-08 | Concurrency and idempotency are explicit | comply | one engine thread owns plans and the RNG; deterministic execIds per fill number keep oms-core dedup on `(orderId, execId)`; a redelivered UNACK is still ignored |
| P-09 | Commands and queries stay separate | n/a | no API |
| P-10 | State transitions go through the state machine and task pipeline | n/a | no OMS state transition changes; the simulator only sends existing commands |
| P-11 | Layering and conventions | comply | planners in `engine`, settings in `config.SimulatorProperties`; records and `@ConfigurationProperties` as the existing code does |
| P-12 | Jackson 3 only | n/a | no JSON handling added |
| P-13 | Errors and validation follow the framework specs | comply | invalid settings fail startup with messages naming the property, as `fill-slices` and `max-tracked-orders` do |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | every AC has a named unit test (table above), written before the planners |
| P-15 | Observability | comply | the engine logs the plan once per order (`Planned {} fills for order {}`, orderId in MDC); each fill keeps its existing log line and the `execution` metric; no new metric needed |
| P-16 | Security | comply | no secrets; settings come from environment variables |
| P-17 | Simplicity and dependencies | comply | no new dependency; two small planner classes behind one interface |
| P-18 | Modules build standalone | comply | only oms-exchange-simulator changes; verified with its own `./gradlew check` |
| P-19 | Documentation follows behaviour | comply | KB pages below and the README updated in this ticket |

## Knowledge Base Updates

- `capabilities/exchange-simulation.md`: describe the fixed and random fill models and link the
  new FR.
- `capabilities/functional-requirements/FR-028-slice-fills.md`: say that it is the fixed model and
  point to the random model.
- New `capabilities/functional-requirements/FR-058-simulate-exchange-like-fills.md`. The number is
  the next free one. It covers the random fill count,
  round-lot sizes, tick-offset prices clamped to the limit, gaps and the seed.
- `architecture/context/exchange-simulator.md`: the behaviour and configuration table gain the fill
  model and its settings.
- `tools/mission-control.md`: a load-suite run needs `SIMULATOR_FILL_MODEL=fixed`.
- `oms-exchange-simulator/README.md`: the partial-fills section, the configuration table and the
  limitation for a replace that raises the quantity mid-plan.
