# Design — SPEC-0138: Fetch reference price outside the database transaction

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- **Where the price is fetched today.**
  - `oms-core/src/main/java/org/example/oms/service/command/validation/OrderRules.java`: the rule
    `reference-price-available` (and `max-order-notional` and `max-open-exposure` after it) call the
    private `checkPrice(in)`. It is cached per create in the context's metadata, so there is one call
    per create, and it stores a quoted MARKET price as the order's `referencePx`.
  - `checkPrice` calls `PreTradeLimitService.checkPrice(order)`
    (`service/limits/PreTradeLimitService.java:87`). For `MARKET` and `MARKET_ON_CLOSE` that is
    `referencePriceSource.lastPrice(symbol)`.
- **The price client.** `service/limits/PriceServiceReferencePriceSource.java`: `GET
  /api/market-data/quotes/{symbol}` with a `RestClient`, connect 1 s and read 3 s
  (`config/PriceServiceConfig.java`, settings `oms.pre-trade.price-service.*`).
  - Answers `ReferencePrice.quoted(last)`, `noQuote()` (404, or no positive last) or
    `unavailable()` (anything else, WARN). It never throws.
  - Interface: `service/limits/ReferencePriceSource.java`.
- **The transaction.** The rules run in `ValidateOrderTask` inside `OrderCreateCommandProcessor`'s
  pipeline, in the transaction `CommandDispatcher` begins with its `TransactionTemplate`
  (SPEC-0137). The create has used its connection before this rule (reference-data reads, the
  resent-create check, the limit read), so the price call holds it.
- **The account lock.** `max-open-exposure` locks the account's limit row
  (`PreTradeLimitService.openExposure` → `findLockedByAccount`) after the price is known. The call is
  not made under that lock.
- **Dispatch.** `CommandDispatcher.dispatch` binds the origin (`CommandContext.bind`), runs
  `runInTransaction`, then writes a `REFUSED`/`FAILED` row. Every entry point (REST, Kafka listener,
  jobs) dispatches there, on the calling thread. REST runs under open-in-view, but the EntityManager
  takes a connection lazily, and nothing on the command path reads the database before dispatch. So
  no connection is held before `runInTransaction` begins.
- **Tests.**
  - The integration suite replaces the source with `StubReferencePrices.Stub` (`@Primary`, records
    the symbols it was asked for).
  - `PreTradeLimitPriceServiceIntegrationTest` switches the stub off and serves prices from a JDK
    `HttpServer`.
  - `PriceServiceReferencePriceSourceTest` tests the client against an `HttpServer`.
- **Closest examples.**
  - `CommandContext` (a thread-bound value set by the dispatcher around the command);
  - the decorator pattern of the price client;
  - the existing `PreTradeLimitMetrics` for metric naming.
- Read: `oms-knowledge-base/capabilities/functional-requirements/FR-057-enforce-pre-trade-limits.md`,
  `architecture/context/price-service.md`, `framework/validation-engine.md`,
  `architecture/patterns/transaction-handling.md`.

## Approach

Two parts: fetch the price before the transaction, and put a circuit breaker in front of the price
service.

### 1. Fetch before the transaction

A new hook lets a command type's work that must not run in the transaction happen first.

```java
// org.example.oms.service.command
/** Work a command needs before its transaction begins (SPEC-0138). */
@FunctionalInterface
public interface BeforeTransaction {
    /** Prepares the command; the returned scope is closed when its dispatch ends. */
    Scope prepare(Command command);

    interface Scope extends AutoCloseable {
        @Override void close();   // no checked exception
    }

    BeforeTransaction NONE = command -> () -> { };
}
```

`CommandDispatcher` takes a `BeforeTransaction` and wraps the transaction in its scope:

```java
public CommandDispatch dispatch(Command command, CommandOrigin origin) {
    CommandOrigin outer = CommandContext.bind(origin);
    try (BeforeTransaction.Scope prepared = beforeTransaction.prepare(command)) {
        Attempt attempt = runInTransaction(command, origin);
        return logged(command, origin, attempt);
    } finally {
        CommandContext.restore(outer);
    }
}
```

`ReferencePricePrefetch` (`service/limits`, `@Component implements BeforeTransaction`) is the one
implementation:
- For an `OrderCreateCmd` whose order is `MARKET` or `MARKET_ON_CLOSE` and has a symbol, it calls
  `referencePriceSource.lastPrice(symbol)` and binds the answer for the symbol on the thread
  (`PrefetchedReferencePrice.bind(symbol, price)`, a small holder with a `ThreadLocal`). The scope
  clears the binding again.
- For anything else it does nothing and returns an empty scope.

`PreTradeLimitService.checkPrice` for `MARKET`/`MARKET_ON_CLOSE` uses the bound price for that
symbol when there is one, and calls the source otherwise:

```java
case MARKET, MARKET_ON_CLOSE -> PrefetchedReferencePrice.of(order.getSymbol())
        .orElseGet(() -> referencePriceSource.lastPrice(order.getSymbol()));
```

- **Direct callers keep working.** A caller that runs the processor without the dispatcher, such as
  the test helper `createOrder` or a future caller, still gets a price, fetched inside its
  transaction as before.
- **Same answers.** The price, and the `quoted`/`noQuote`/`unavailable` reason, are the same values
  as before, so the rules' refusals, messages, metrics and the `referencePx` are unchanged.
- **Where it is wired.** `CommandDispatcher` gets `BeforeTransaction` as a fifth constructor
  argument. Spring injects the single `ReferencePricePrefetch` bean. Unit tests that build a
  dispatcher pass `BeforeTransaction.NONE`.

### 2. Circuit breaker

`CircuitBreakingReferencePriceSource` (`service/limits`, implements `ReferencePriceSource`)
decorates the HTTP client. `PriceServiceConfig` now returns it, wrapping
`PriceServiceReferencePriceSource`, as the `ReferencePriceSource` bean. Hand-written state machine,
thread-safe with an `AtomicReference<State>`:

| State | `lastPrice(symbol)` |
|---|---|
| CLOSED | calls the delegate. `UNAVAILABLE` adds one to the consecutive-failure count; `QUOTED` or `NO_QUOTE` resets it. On reaching the threshold → OPEN until now + open period, WARN "Price service circuit opened after {n} consecutive failures; MARKET orders are refused for {period}", gauge 1 |
| OPEN, before the period ends | returns `ReferencePrice.unavailable()` at once, no call; DEBUG line |
| OPEN, period over | the first caller takes the trial (CAS to HALF_OPEN) and calls the delegate. Success → CLOSED, count 0, INFO "Price service circuit closed", gauge 0. Failure → OPEN for another period, WARN. Callers during the trial get `unavailable()` at once |

- Settings, under `oms.pre-trade.price-service.circuit` in `application.yml`:
  - `failure-threshold: ${OMS_PRICE_SERVICE_CIRCUIT_FAILURES:5}` (0 = no breaker: always CLOSED);
  - `open-for: ${OMS_PRICE_SERVICE_CIRCUIT_OPEN_FOR:30s}`.
- Gauge `oms.pretrade.price_service.circuit_open` (0 or 1), beside `oms.pretrade.limit.refusals`.
- **Dashboard.** `DashboardMetricCoverageTest` (SPEC-0133) fails on a registered metric that no
  dashboard queries. The gauge is added as a second query to the OMS Overview panel that already
  shows the `no_reference_price` refusals (`oms-core/grafana/dashboards/oms-overview.json`), legend
  "price service circuit open": an operator sees the refusals and their cause together. No new alert:
  while the circuit is open, MARKET creates are refused as `no_reference_price`, which
  `oms-pretrade-config-refusals` already alerts on; its runbook entry names the circuit as a cause.
- A `Clock` is injected for tests; production uses `Clock.systemUTC()`.
- The refusal itself is unchanged: an open circuit returns `unavailable()`, and the existing rule
  refuses "No reference price is available for X: the price service is unavailable", with the
  existing `no_reference_price` refusal metric.

Map of What Changes:

| Proposal | Where |
|---|---|
| Price fetched before the transaction, no connection held while waiting, no second call | `BeforeTransaction` in `CommandDispatcher`; `ReferencePricePrefetch`; `PreTradeLimitService.checkPrice` reads the binding |
| Circuit breaker, refused at once while open, trial after the period | `CircuitBreakingReferencePriceSource`, wired in `PriceServiceConfig` |
| WARN/INFO lines and gauge | same class; the gauge is drawn on the OMS Overview dashboard (below) |
| Refusals and other commands unchanged | rules untouched; prefetch only for MARKET/MOC creates |

## Contract Changes

None — no API, schema or message changes. The answers are the same.

## Data & Persistence

None — no schema change. The `referencePx` stored on a MARKET order is the same value, fetched
earlier.

## Events & Messaging

None — no event, outbox or topic change. Kafka creates are prefetched like REST creates, because
both dispatch through `CommandDispatcher`.

## Domain, State & Orchestration

None — no state transition, task or rule changes. The rule `reference-price-available` reads the
same `ReferencePrice`; only where it was fetched changes.

## Alternatives & Decisions

- **D1 — A generic `BeforeTransaction` hook in the dispatcher, implemented once for prices.**
  - Rejected: a `beforeTransaction` attribute on `CommandType`. `CommandRegistrations.types(…)`
    would need the price service, and every test that builds the registry would change.
  - Rejected: prefetch inside `OrderCreateCommandProcessor`. The dispatcher's transaction is
    already open when the processor runs (SPEC-0137).
  - Rejected: a price cache in front of the client (Open Questions in the proposal: it would value
    a risk check at an older price).
- **D2 — Hand-off through a thread-bound binding**, like `CommandContext`. The dispatcher, the
  processor and the rules run on one thread, and the scope clears the binding. The alternative was
  threading the price through `OrderCreateCmd` or the task context. The first is generated
  (P-03); the second is built inside the transaction, too late.
- **D3 — The binding is keyed by symbol and used only when the symbols match.** A create values
  only its own symbol; a mismatch (impossible today) falls back to calling the source rather than
  using a wrong price.
- **D4 — A hand-written circuit breaker, no new dependency.** Resilience4j or Spring Cloud
  CircuitBreaker would add a dependency for about 80 lines of state machine with one consumer (P-17).
  The behaviour needed (consecutive failures, fixed open period, one trial) is small and fully
  unit-testable with a clock.
- **D5 — Only `UNAVAILABLE` counts as a failure.** "No quote" is a healthy answer (proposal).
- **D6 — Callers during the half-open trial are refused, not queued.** Queuing would hold REST and
  listener threads; the refusal is the same answer an outage gives.
- **D7 — No separate connection budget for REST and Kafka** (deferred in the proposal). With no
  outside call inside a transaction and every database wait bounded (SPEC-0136), a split pool would
  only halve each side's headroom.
- **D8 — An exception from the price client is an unavailable price** (independent review). The
  client answers and never throws, but a bug could. The breaker counts an exception as a failure in
  CLOSED and rethrows it; a trial that ends in anything but a quote or "no quote", an `Error`
  included, opens the circuit again (decided in a `finally`, so the circuit cannot stay in its trial
  state). `ReferencePricePrefetch` turns a `RuntimeException` into `unavailable()` with a WARN line,
  so the create is refused by the rule and logged REFUSED, as an outage is, instead of escaping
  before the transaction with no command-log row.
- **D9 — The prefetch runs before deduplication and validation** (independent review). A resent
  MARKET create, an invalid one, or one for an unknown account now asks for its price too, where
  before the rule list stopped earlier. Accepted: it is one bounded call, made with no connection
  held, and during an outage the circuit makes it immediate. Checking these first would need the
  database before the transaction, which is what this ticket removes.
- **D10 — The in-transaction fallback stays, unlogged.** `checkPrice` asks the price service itself
  when nothing was bound (a caller that does not go through the dispatcher). Every create goes
  through the dispatcher today, and AC-3's count tests fail if the fallback is taken.

No new dependency, no build change.

## Risks & Mitigations

- **The binding leaks to a later dispatch on the same thread** (pooled listener and request
  threads). Mitigation: the scope is closed in try-with-resources around the whole dispatch, and
  closing clears it. A unit test checks that the binding is gone after `close`, including when the
  dispatch throws.
- **Something reads the database before dispatch on the REST path** (open-in-view would then hold a
  connection across the prefetch). Mitigation: AC-1's test runs with a pool of one connection; a
  held connection would make the concurrent fill wait.
- **The circuit is per instance.** Each oms-core instance learns the outage on its own: up to
  threshold × 4 s of slow refusals per instance. Acceptable, and documented.
- **A tripped circuit refuses MARKET orders for up to 30 s after the service recovers.** Mitigation:
  the trial call closes it on the first create after the period. The setting can be lowered, and the
  gauge and log lines show the state.
- **Stale price.** The price is fetched a few milliseconds earlier than before (before the
  transaction instead of within it), never reused across creates. No semantic change.

## Test Strategy

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration | `ReferencePriceOutsideTransactionIntegrationTest#restMarketCreateHoldsNoConnectionWhileItWaitsForItsPrice` | Own world: pool of 1, stub off, a JDK `HttpServer` price service that answers `AAPL` after 2 s with `last` 170. A REST MARKET create runs on a worker thread. While it waits (the server has the request), a REST fill for another `LIVE` order answers 2xx in under 1 s. The create then answers 2xx; its order's `reference_px` is 170 |
| AC-2 | integration | `…#kafkaMarketCreateHoldsNoConnectionWhileItWaitsForItsPrice` | As AC-1 with the create sent over Kafka: the REST fill answers in under 1 s while the server holds the create's request; the order is stored once with `reference_px` 170 |
| AC-3 | integration + unit | `PreTradeLimitIntegrationTest` (stub) new `#marketCreateAsksForItsPriceOnce`, `#limitCreateAsksForNoPrice`; `ReferencePricePrefetchTest`; `PreTradeLimitServiceTest#checkPriceUsesThePrefetchedPrice`; `CommandDispatcherTest#preparesBeforeTheTransactionAndClosesAfter` | One request per MARKET create in the stub's log, none for LIMIT/STOP/STOP_LIMIT or a fill. Unit: prefetch binds for MARKET/MOC creates only; `checkPrice` takes the binding without calling the source and calls it when nothing is bound; the dispatcher prepares before `getTransaction` and closes the scope after the row is written, also when the command throws |
| AC-4 | integration + unit | `ReferencePriceOutsideTransactionIntegrationTest#circuitOpensAndRefusesWithoutACall` (threshold 2, open for 2 s); `CircuitBreakingReferencePriceSourceTest#opensAfterTheThreshold`, `#refusesWithoutACallWhileOpen`, `#noThresholdNoBreaker` | After two creates answered 500 by the server: the next MARKET create is refused in under 200 ms with the "is unavailable" message, the server got no request for it, `oms.pretrade.limit.refusals{limit=no_reference_price}` grew, gauge reads 1, the WARN line is in the output |
| AC-5 | integration + unit | `…#circuitClosesAfterASuccessfulTrial`; `CircuitBreakingReferencePriceSourceTest#successfulTrialCloses`, `#failedTrialReopens`, `#callersDuringTheTrialAreRefused` | After the open period the next create makes one request; on success it is accepted, gauge 0, INFO line; the following create calls normally. Unit: failed trial reopens for another period; concurrent callers during the trial are refused without a call |
| AC-6 | integration + unit | `…#noQuoteNeverOpensTheCircuit`; `CircuitBreakingReferencePriceSourceTest#noQuoteIsNotAFailure` | Threshold + 1 creates answered 404: each refused "has no quote", every one reached the server, gauge 0 |
| AC-7 | integration | `PreTradeLimitIntegrationTest`, `PreTradeLimitPriceServiceIntegrationTest`, `PriceServiceReferencePriceSourceTest`, `OrderRulesTest`, `PreTradeLimitRulesTest`, `PreTradeLimitServiceTest` (existing) and `./gradlew check` | Unchanged and passing |

The new integration class `ReferencePriceOutsideTransactionIntegrationTest` has its own world
(`isolate("pricefetch", "commands-price-fetch")`, group `oms-price-fetch`) with:
- `spring.datasource.hikari.maximum-pool-size=1` and `minimum-idle=1`;
- `oms.test.stub-reference-prices=false`, with the price service URL pointing at its `HttpServer`;
- circuit threshold 2 and open period 2 s.

The server's behaviour is set per test (delay, 500, 404, quote) and it counts requests. Each circuit
test leaves the circuit closed: it waits out the period and lets a successful trial through, so the
tests do not depend on their order.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract touched; the existing generated `Quote` is read as before |
| P-02 | Specification before code, generated models only | comply | Only the generated `Quote` model is used for the price service's answer |
| P-03 | Never edit generated code | comply | Nothing generated changes; the price is not threaded through the generated command (D2) |
| P-04 | Contracts evolve compatibly | n/a | No contract touched |
| P-05 | Every state change is recorded in the event log | comply | No state change added; a MARKET create still records its event with the same `referencePx` |
| P-06 | Kafka only through the transactional outbox | comply | No publishing code touched |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change |
| P-08 | Concurrency and idempotency are explicit | comply | The binding is thread-confined and cleared per dispatch; the breaker's state is one `AtomicReference` with CAS for the trial (D6); duplicate creates still refused by the rules |
| P-09 | Commands and queries stay separate | comply | Command path only |
| P-10 | State transitions go through the state machine and task pipeline | comply | Rules and pipeline unchanged; only the price's source moves before the transaction |
| P-11 | Layering and conventions | comply | Hook interface in `service.command`, implementation and breaker in `service.limits`, wiring in `config.PriceServiceConfig`; settings under the existing `oms.pre-trade.price-service` prefix |
| P-12 | Jackson 3 only | comply | No JSON code added; tests write the quote JSON as text |
| P-13 | Errors and validation follow the framework specs | comply | Same rule, same refusal message and problem; fail closed unchanged |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Test Strategy; the integration tests of AC-1, AC-2 and AC-4 are written first and fail on today's code (the fill waits for the create's connection; every create calls the server) |
| P-15 | Observability | comply | WARN when the circuit opens, INFO when it closes, gauge `oms.pretrade.price_service.circuit_open` on the OMS Overview dashboard (`DashboardMetricCoverageTest`); the price call keeps its observation, now outside the transaction's spans |
| P-16 | Security | n/a | No security-relevant change; the price service URL is configuration as before |
| P-17 | Simplicity and dependencies | comply | No new dependency (D4); one small interface, three small classes |
| P-18 | Modules build standalone | comply | oms-core only |
| P-19 | Documentation follows behaviour | comply | Pages below |

## Knowledge Base Updates

- `capabilities/functional-requirements/FR-057-enforce-pre-trade-limits.md` — the reference price
  is fetched before the create's transaction; the circuit breaker and its two settings.
- `architecture/context/price-service.md` — oms-core's client: fetched before the transaction,
  circuit breaker, what an open circuit answers.
- `architecture/patterns/transaction-handling.md` — rule: no call to another service inside a
  command's transaction; `BeforeTransaction` is where such work goes.
- `infrastructure/observability.md` — runbook entry: circuit open (gauge, WARN line, what to check,
  the two settings), under `oms-pretrade-config-refusals`, which fires while the circuit refuses.
- `oms-core/README.md` — the two environment variables.
- `log.md` — R-3 closed (SPEC-0138).
