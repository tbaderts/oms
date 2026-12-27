---
aliases: [architecture/exchange-simulator, oms-concepts/exchange-simulator]
type: Component
title: "Exchange Simulator"
description: "FIX exchange simulator that acknowledges, fills, rejects and cancels OMS market orders so the lifecycle can run end to end."
tags: [component, exchange-simulator, fix, kafka, testing]
status: stable
version: "1.0"
updated: "2026-12-26T18:58:00Z"
component: "exchange-simulator"
generated: { by: claude-code/claude-opus-5-5, at: "2026-11-25T12:00:00Z" }
sources:
  - resource: "repo:oms-exchange-simulator/src/main/java/org/example/simulator/ExchangeSimulatorApplication.java"
  - resource: "repo:oms-exchange-simulator/src/main/resources/application.yml"
  - resource: "repo:oms-exchange-simulator/src/main/java/org/example/simulator/engine/LimitPriceRules.java"
  - resource: "repo:oms-exchange-simulator/src/main/java/org/example/simulator/engine/RandomFillPlanner.java"
  - resource: "repo:oms-exchange-simulator/src/main/java/org/example/simulator/engine/ExchangeEngine.java"
  - resource: "repo:oms-exchange-simulator/src/main/java/org/example/simulator/marketdata/ReferencePriceService.java"
  - resource: "repo:oms-exchange-simulator/src/main/java/org/example/simulator/marketdata/PriceServiceQuoteClient.java"
  - resource: "repo:oms-exchange-simulator/src/main/java/org/example/simulator/kafka/errors/KafkaErrorHandlingConfig.java"
  - resource: "repo:oms-exchange-simulator/src/main/java/org/example/simulator/kafka/CommandGateway.java"
---
# Exchange Simulator

The venue simulator: a separate service that plays the market for oms-core (SPEC-0001). Capability:
[Exchange Simulation](../../capabilities/exchange-simulation.md). Context: [System Context](system-context.md).

## 1. Purpose

The OMS has no market connectivity. Without something on the other side, an order would stay in
UNACK forever, and acks, fills, rejects and cancels could only be tested by sending each command by
hand. `oms-exchange-simulator` plays the venue. It reads the OMS's order stream and answers each
order the way an exchange does, with FIX semantics, so the whole order lifecycle can run end to
end.

It is a separate, independently deployable service. It talks to oms-core only through Kafka and the
shared contracts in `oms-contracts`, exactly as a real venue adapter would. To test against a real
venue, switch it off.

**Market orders only (SPEC-0022).** The simulator works an order only when its `OrderMessage` has
`leg` MKT: a standalone market order, or a market order placed from a client order. A client order
(`leg` CLI) stays in the OMS. Its messages, and those of a producer that sets no leg, are ignored
before any bookkeeping: no ack, fill or cancel reject (`ExchangeEngine.handle`,
`ExchangeEngineLegTest`).

## 2. Message Flow

```mermaid
sequenceDiagram
    participant OMS as oms-core
    participant K as Kafka
    participant SIM as exchange simulator
    OMS->>K: OrderMessage(state=UNACK) on oms_orders   [NewOrderSingle 35=D]
    K->>SIM: evaluate economics
    alt rejected
        SIM->>K: OrderRejectCmd on commands           [ExecType=8]
    else accepted
        SIM->>K: OrderAcceptCmd                       [ExecType=0]
        SIM->>K: ExecutionCreateCmd × n (marketable)  [ExecType=F]
        SIM->>K: OrderCancelCmd (IOC not marketable)  [ExecType=4]
    end
    OMS->>K: OrderMessage(cancelState=PCXL)           [OrderCancelRequest 35=F]
    alt open quantity
        SIM->>K: OrderCancelCmd                       [ExecType=4]
    else unknown order or nothing open
        SIM->>K: OrderCancelRejectCmd                 [OrderCancelReject 35=9]
    end
    OMS->>K: OrderMessage(cancelState=PMOD, pending values) [OrderCancelReplaceRequest 35=G]
    alt open, pending orderQty ≥ filled
        SIM->>K: OrderReplaceCmd                      [ExecType=5]
    else unknown order, nothing open, or below filled
        SIM->>K: OrderCancelRejectCmd                 [OrderCancelReject 35=9]
    end
```

| FIX message from the venue | Command sent to oms-core |
|---|---|
| ExecutionReport ExecType=0 (New) | `OrderAcceptCmd` |
| ExecutionReport ExecType=F (Trade) | `ExecutionCreateCmd`, execType `F`, execId a deterministic ULID per fill (SPEC-0087; formerly `<orderId>-F<n>`) |
| ExecutionReport ExecType=8 (Rejected) | `OrderRejectCmd`; its `text` reason lands in the order's `rejectReason` |
| ExecutionReport ExecType=4 (Canceled) | `OrderCancelCmd` |
| ExecutionReport ExecType=5 (Replaced) | `OrderReplaceCmd` (SPEC-0023) |
| OrderCancelReject (35=9) | `OrderCancelRejectCmd`; its `text` reason lands in the order's `rejectReason`. On an order in PMOD it refuses the replace |

All commands are keyed by orderId, so one order's commands share a partition and oms-core applies
them in the order sent: the ack is always processed before the fills.

## 3. Triggers

The simulator sees every update the OMS publishes, including the OMS's own echoes of the
simulator's answers. It reacts to exactly three triggers:

1. **New order:** the first message for an orderId with `state = UNACK`.
. **Replace request** (SPEC-0023): a change of `cancelState` into `PMOD` compared with the last
   message seen for that order, with `pendingOrderQty` and `pendingPrice`.

Every answer carries a stable `commandId`:
- An accept, reject, cancel, replace and cancel reject derive it from the OMS event they answer:
  `<orderId>-ACK-<eventId>`, `<orderId>-REJ-<eventId>`, `<orderId>-CXL-<eventId>`,
  `<orderId>-REPL-<eventId>` or `<orderId>-CXLREJ-<eventId>`.
- A fill derives it from its `execId`: `FILL-<execId>`. The `execId` is itself derived from the order
  and the fill's number, so it is the same on a replay (SPEC-0087).
- An answer to a message without an event id, a fill excepted, gets a random UUID.

If Kafka replays a new order after a simulator restart, the simulator accepts it again under the same
id. oms-core refuses that accept as a duplicate and acknowledges it, so it is not dead-lettered and
does not hold the order (SPEC-0151). Its fills behave the same as long as the fill plan is the same:
- **`fixed` fill model:** the plan repeats, so every fill is a duplicate.
- **`random` fill model** (the compose default): the restarted simulator draws a new plan. A fill
  number oms-core already has is acknowledged as a duplicate, whatever its new quantity; a further one
  is new and is applied, or dead-lettered when it exceeds the order's open quantity. An order
  interrupted between two fills can therefore end underfilled or held.
- **A changed reference price** can turn the repeated accept into a reject, which has an id of its own
  and is refused by the order's state.

If Kafka replays a cancel request after its reject has been applied, the state precondition
holds again, but the answer carries an id oms-core has already applied, so it is refused.
This survives simulator restarts, because the id comes from the OMS event, not from a counter.

In oms-core's event log, a cancel request appears as `CXL_REQUEST`, followed by `CXL` when the
simulator confirms it or `CXL_REJ` when it refuses it.

Everything else is ignored. This makes the simulator idempotent: a redelivered order or a repeated
PCXL message triggers nothing. oms-core is idempotent on its side as well, because every command's
precondition stops holding once the command has been applied (see
[Order Lifecycle §4.9.1](../../domain/concepts/order-lifecycle.md)).

## 4. Order Economics

Each symbol has one **reference price**: the price marketable quantity fills at and limit prices
are checked against. There is no order book, bid or ask.

### 4.1 Reference prices (SPEC-0073, SPEC-0079)

`ReferencePriceService` answers from, in order:

1. **Its cache**: the price service's answers, including "no price", kept for `quote-ttl` (default
   5 min).
2. **The [Price Service](price-service.md)**, `GET /api/market-data/quotes/{symbol}`: the quote's
   `last`, the same price [order entry](../../ui/order-entry.md) shows the trader. That is a live
   Alpha Vantage price within the price service's budget, else its last end-of-day close. Used when
   `SIMULATOR_PRICE_SERVICE_URL` is set. Timeouts: connect 2 s, read 3 s.
3. **The static `simulator.reference-prices`**, when no URL is set, the price service cannot be
   reached or answers an error, or it has no price for the symbol (404). Fallbacks are not cached.

A symbol priced by none of them is rejected (`Unknown symbol <s>`). The price service's price wins
over the static one, so AAPL trades at the market price, or at its last known close. After an
outage, the price service is left alone for `provider-backoff` (default 60 s). Lookups run on the
engine's single thread, so this bounds how long a dead price service can hold up the venue to one
read timeout per back-off period.

The simulator has no market data provider and no key of its own (SPEC-0079). Before that, it asked
Alpha Vantage directly, through its own client and cache, on the same key as oms-ui.

### 4.2 Fill models (SPEC-0124)

When a marketable order is accepted, a `FillPlanner` plans every execution it trades in. For each
one it sets the quantity, the price and the gap after the previous execution. The engine trades the
plan on its single thread. An execution with no gap trades at once. The next one is scheduled its
gap after the previous execution, so a late task never shortens a gap. The plan stops as soon as the
order is done.

| `simulator.fill-model` | Executions | Price | Gaps |
|---|---|---|---|
| `fixed` (application default) | `fill-slices` equal slices ([FR-028](../../capabilities/functional-requirements/FR-028-slice-fills.md)) | the reference | first at once, then `fill-delay` |
| `random` (compose default) | uniformly 1 … min(`max-fills`, round lots). Below one round lot: one execution. All but the last are whole round lots. | the reference rounded to its tick, ± a uniform 0 … `price-ticks` ticks; capped at a buy limit, floored at a sell limit, at least one tick | first at once, then uniform in [`min-delay`, `max-delay`] |

The random model ([FR-058](../../capabilities/functional-requirements/FR-058-simulate-exchange-like-fills.md))
uses one generator, which draws in a fixed order. With `seed` set, the same orders give the same
executions. With 6 maximum fills, about one 1,000-share order in six fills in a single execution.
Because prices differ between executions, `avgPx` is a real weighted average.

### 4.3 Cancels and replaces

A cancel request for an order with open quantity cancels it. If a fill sequence is still running,
the remaining executions are dropped. A cancel request for a filled, cancelled, rejected or unknown
order is refused (`Too late to cancel` / `Unknown order`).

A replace request (SPEC-0023) for an open order whose pending quantity, if any, is at least what it
has filled is confirmed: the open quantity becomes the pending quantity less the filled, and slices
already scheduled never fill beyond it. A price change affects only later evaluations. A replace
request for an order with nothing open, a pending quantity below its filled quantity, or an unknown
order is refused (`Too late to replace` / `Unknown order`). A market order placed from a client order
receives its client's price change this way.

## 5. Configuration

| Property | Env var | Default |
|---|---|---|
| `simulator.price-service.url` | `SIMULATOR_PRICE_SERVICE_URL` | none: static prices only (compose: http://price-service:8098) |
| `simulator.quote-ttl` | `SIMULATOR_QUOTE_TTL` | 5m |
| `simulator.provider-backoff` | `SIMULATOR_PROVIDER_BACKOFF` | 60s |
| `simulator.reference-prices.<SYMBOL>` | — | the fallback: AAPL 170.00, MSFT 420.00, IBM 250.00, NVDA 120.00, INTC 86.96 |
| `simulator.price-collar.tiers` / `.default-percent` | — | `{max-reference: 25.00, percent: 10}`, `{max-reference: 50.00, percent: 5}`; 3 |
| `simulator.fill-model` | `SIMULATOR_FILL_MODEL` | fixed (compose: random) |
| `simulator.fill-slices` | `SIMULATOR_FILL_SLICES` | 1 (fixed model) |
| `simulator.fill-delay` | `SIMULATOR_FILL_DELAY` | 0ms (fixed model) |
| `simulator.random-fills.max-fills` | `SIMULATOR_MAX_FILLS` | 6 (at least 1) |
| `simulator.random-fills.round-lot` | `SIMULATOR_ROUND_LOT` | 100 (at least 1) |
| `simulator.random-fills.min-delay` / `.max-delay` | `SIMULATOR_FILL_DELAY_MIN` / `SIMULATOR_FILL_DELAY_MAX` | 50ms / 500ms (min ≤ max) |
| `simulator.random-fills.price-ticks` | `SIMULATOR_PRICE_TICKS` | 2 (at least 0) |
| `simulator.random-fills.seed` | `SIMULATOR_FILL_SEED` | empty: a different run each time |
| `simulator.last-mkt` | `SIMULATOR_LAST_MKT` | XSIM |
| `simulator.order-topic` | `ORDER_TOPIC` | oms_orders |
| `simulator.command-topic` | `COMMAND_TOPIC` | commands |
| `simulator.max-tracked-orders` | — | 100000 (oldest orders are forgotten beyond this) |
| `spring.kafka.consumer.auto-offset-reset` | `SIMULATOR_OFFSET_RESET` | latest (a new group does not replay order history) |
| `kafka.error-policy.retry-for` | `KAFKA_RETRY_FOR` | PT2M (SPEC-0077) |
| `kafka.error-policy.initial-interval` / `.max-interval` | `KAFKA_RETRY_INITIAL` / `KAFKA_RETRY_MAX` | PT0.5S / PT30S |
| `kafka.topics.replication-factor` | `KAFKA_TOPIC_REPLICATION_FACTOR` | 1 (for the dead-letter topics it creates) |

**Kafka failures (SPEC-0077).** The simulator follows the
[Kafka error policy](../patterns/kafka-messaging.md#error-policy-every-consumer-and-producer):
- **Order consumer.** It reads `oms_orders` as bytes and decodes them in `OrderMessageDecoder`.
  `orderErrorHandler` retries a retryable failure for `retry-for`, then sends the record to
  `oms_orders.oms-exchange-simulator.DLT`. A record that cannot be decoded, or a failure that
  cannot succeed, goes there at once.
- **Command producer.** `CommandGateway` sends asynchronously; the Kafka client retries for
  `retry-for`. A command that still fails is written to `commands.oms-exchange-simulator.DLT`
  (Avro, or JSON if it cannot be serialized) by `CommandDeadLetterPublisher`. The engine never
  waits on a send.
- Both dead-letter topics are created at startup with the partition count of their source topic.

## 6. Running It

```bash
cd oms-exchange-simulator && ./gradlew bootJar
cd .. && docker compose up -d --build oms-core price-service exchange-simulator
```

oms-core must run with `KAFKA_ENABLED=true`. Then create an order (see `oms-core/rest.http`):

- symbol AAPL, MARKET: ends FILLED, at the price service's price for it: its live price with a key, else its last end-of-day close (170.00 from the seed);
- any other symbol the price service prices (e.g. GOOGL with a key), MARKET: ends FILLED;
- symbol ZZZZ: ends REJ;
- LIMIT BUY 165 on AAPL at 170.00 (no key): rests LIVE. Send `OrderCancelRequestCmd` for it and it ends CXL;
- LIMIT BUY 175.11 on AAPL at 170.00: ends REJ (collar); 170.005 ends REJ (tick).

To use live prices, put `ALPHAVANTAGE_API_KEY=<key>` in the root `.env`; compose passes it to the
price service only (SPEC-0079).

## 7. Observability

- Counters in Mimir: `simulator_orders_received`, `simulator_acks`, `simulator_executions`,
  `simulator_rejects`, `simulator_cancels`, `simulator_cancel_rejects`, `simulator_replaces`
  (SPEC-0023). Their current values are at `http://localhost:8094/actuator/metrics/{name}`, with dots
  in the name (`simulator.orders.received`).
- `simulator_reference_price_lookups{source, outcome}` (SPEC-0073), one per reference price
  lookup. `source` says where the price came from: `CACHE`, `PRICE_SERVICE`, `STATIC`, or `NONE`
  (rejected as unknown). `outcome` is `FOUND` when the price service's price was used, otherwise why
  it was not: `NOT_FOUND`, `NOT_CONFIGURED` or `UNREACHABLE`. A rising
  `source="STATIC",outcome="UNREACHABLE"` means the price service is down. The provider's own quota is
  watched on the price service (`oms_price_provider_budget_remaining`).
- Every log line about an order carries `orderId` in the MDC.
- Kafka observation is enabled on the template and the listener, so trace context crosses the
  simulator.
- `kafka_dead_letters{service="oms-exchange-simulator"}` counts dead letters by topic, side
  and exception; `kafka_dead_letters_failed` counts dead letters that could not be written.

## 8. Load Suite

The load suite is from SPEC-0024. It drives a scripted, repeatable order flow through oms-core
while the simulator acks and fills, and it records the result. The simulator takes part unchanged.

The suite needs the **fixed** fill model. Its validity check expects exactly one accept plus
`SIMULATOR_FILL_SLICES` fills per order, but the compose stack defaults to `random` (SPEC-0124).
Start the stack with `SIMULATOR_FILL_MODEL=fixed` for a load run.

For runs at a configurable rate, with live latency charts and AI investigation, use
[Mission Control](../../tools/mission-control.md) (SPEC-0055). This JUnit suite stays the fixed-shape baseline.

**Where and when it runs.**
- The suite is `LoadSuiteRunnerTest` in oms-core test scope, package `org.example.oms.load`.
- It is gated by `OMS_LOAD_SUITE=true`, so CI and `./gradlew check` skip it.
- It needs the running compose stack: oms-core on 8090 with `KAFKA_ENABLED=true`, the exchange
  simulator, and Mimir with `OTLP_EXPORT_ENABLED=true` (compose sets it).

**What it does.**
1. It checks that Mimir answers and stops with its URL if not. It finds the oms-core under test there
   by its process start time, and stops if that instance exports no metrics. Then it reads the counters from
   `/actuator/metrics` and the SLA histograms from Mimir (SPEC-0168).
2. It submits `OMS_LOAD_ORDERS` MARKET orders through `POST /api/command/execute`, with
   `OMS_LOAD_CONCURRENCY` in flight.
3. It waits until every order is terminal (FILLED, CXL, REJ or CLOSED).
4. It reads the metrics again. The services push every 15 s, so it waits up to 60 s until each
   histogram in Mimir holds as many observations as oms-core counts. Figures that are still missing
   make the run invalid: the report is written without them and names them, and the test fails.

**What it measures.**
- **Throughput:** commands applied per second of wall time, from the first submit until the last
  order is terminal. The count is the REST creates plus the delta of
  `oms.commands.consumed{outcome="applied"}`, which covers the accepts and fills the
  simulator sent.
- **Latency:** p50, p95 and p99 of each order SLA timer (`oms_order_time_to_ack`,
  `oms_order_oms_processing_time`, `oms_order_market_round_trip`, `oms_order_time_to_market`).
  They are interpolated from the `_bucket` deltas in Mimir of this run the way PromQL
  `histogram_quantile` does, so earlier traffic does not count. Their precision is the bucket
  bounds.

**The report.**
- `LoadReportWriter` writes a Markdown report to `OMS_LOAD_REPORT_DIR`, by default
  `build/load-reports/`, named `load-baseline-<timestamp>.md`.
- The report records the run configuration (order count, concurrency, fill slices, base URL)
  beside the numbers.
- It also records the run's **write volume**: the PostgreSQL WAL bytes written between the start
  and the end of the run (`pg_current_wal_lsn()` read through `OMS_LOAD_DB_URL`), in total and
  per order (SPEC-0047). It says `n/a` when the database cannot be reached. The figure covers
  everything the database wrote meanwhile, so run on an otherwise idle stack.
- The **current baseline** is [Load Baseline (2026-12-08)](../assessments/load-baseline-2026-12-08.md)
  (SPEC-0101), measured on commit `40f1007`. Its medians of three runs are:
  - 500 orders: 138.67 commands/s, OMS processing p99 198 ms;
  - 5000 orders: 187.18 commands/s, OMS processing p99 153 ms.

  No hop of the asynchronous leg limits it; the limit is upstream of the leg, the client's 8
  creates in flight times the synchronous create latency (see SPEC-0116).
- The baseline taken before SPEC-0020 and SPEC-0022,
  [Load Baseline (2026-11-08)](../assessments/load-baseline-2026-11-08.md), stays as the historical
  reference: 79 commands/s, with OMS processing p99 about 24 ms, on an uncommitted build.

**Baseline evidence (SPEC-0101).** Each run also records what a baseline needs to be reproducible
and diagnosable:
- **Provenance.** The suite runs `git` and `docker` and records the commit sha and time, whether the
  tree was clean, whether `HEAD` is on `origin/main`, and the image id and creation time of the
  running `oms-core` and `oms-exchange-simulator` containers, plus the host.
- **Per-hop figures for the asynchronous leg.** Before the first submit the suite waits until every
  hop's backlog is zero (up to 60 s). During the run it samples each hop's input backlog every
  `OMS_LOAD_SAMPLE_MS`:
  - the outbox relay: gauge `oms.outbox.pending` (and `oms.outbox.oldest.age` as supporting
    evidence);
  - the exchange simulator: the lag of group `exchange-simulator` on `oms_orders`;
  - the oms-core command consumer: the lag of group `orders-group` on `commands`.

  The two lags come from a read-only Kafka Admin client (`KafkaLag`), which never joins a group.
  Each hop's processed count is a counter delta: the count of `oms.outbox.publish` (all
  topics), `simulator.orders.received` from the simulator's `/actuator/metrics`, and
  `oms.commands.consumed` (all outcomes). The report gives each hop's rate, peak and end
  backlog, and names each figure's source.
- **Limiting hop.** A hop's backlog is significant when its peak is at least max(10, 5% of the
  messages it processed). The limiting hop is the most downstream hop with a significant backlog
  (`LimitingHopRule`). If no hop has one, the verdict is "none": the leg kept up, and the limit is
  upstream of it, the client's creates in flight times the synchronous create latency.
- **Validity.** A run is a valid baseline run only if the tree was clean and on `origin/main`, both
  images were built after the commit, every order was FILLED, the Kafka commands applied match the
  filled orders, and the stack was idle at the start. Otherwise the report lists why it is invalid.
  A refused create no longer aborts the run: it is counted as `REFUSED` with the Problem `detail`.
  A terminal order that is not FILLED is counted by state with its `rejectReason` or `text`. An order
  still open at the timeout is counted as `NOT_TERMINAL`.
- **JSON sidecar.** Beside each `load-baseline-<timestamp>.md` the suite writes
  `load-baseline-<timestamp>.json` with the same figures.
- **Summary.** `LoadBaselineSummaryRunnerTest`, gated by `OMS_LOAD_SUMMARY`, reads the `.json`
  reports of three measured runs of one order count. It writes
  `baseline-summary-<orders>-<timestamp>.md` and `.json` with:
  - the medians and spreads of the figures;
  - the median per-hop figures and the limiting hop on those medians, with each run's own verdict;
  - the comparison with 2026-11-08.

  It refuses an invalid run, a warm-up, or anything but exactly three runs (`BaselineSummary`).

| Env var | Default | Meaning |
|---|---|---|
| `OMS_LOAD_SUITE` | (unset) | `true` runs the suite |
| `OMS_LOAD_BASE_URL` | `http://localhost:8090` | oms-core under test |
| `OMS_LOAD_ORDERS` | 500 | orders submitted |
| `OMS_LOAD_CONCURRENCY` | 8 | creates in flight |
| `OMS_LOAD_FILL_SLICES` | 1 | the simulator's `SIMULATOR_FILL_SLICES`, recorded in the report; set both together |
| `OMS_LOAD_REPORT_DIR` | `build/load-reports` | where the report is written |
| `OMS_LOAD_TIMEOUT_SECONDS` | 600 | how long to wait for every order to be terminal |
| `OMS_LOAD_DB_URL` | `jdbc:postgresql://localhost:5432/postgres` | the database whose WAL position is read (the compose database) |
| `OMS_LOAD_DB_USER` / `OMS_LOAD_DB_PASSWORD` | `postgres` / `changeme` | its credentials (the compose defaults) |
| `OMS_LOAD_TOKEN_URI` | `http://localhost:8180/realms/oms/protocol/openid-connect/token` | the identity provider's token endpoint (SPEC-0097) |
| `OMS_LOAD_CLIENT_ID` / `OMS_LOAD_CLIENT_SECRET` | `oms-dev-tools` / `dev-tools-secret` | client credentials of the `oms-client` token that creates and reads orders |
| `OMS_LOAD_OPS_CLIENT_ID` / `OMS_LOAD_OPS_CLIENT_SECRET` | `oms-ops-dev` / `dev-ops-secret` | client credentials of the `oms-ops` token that closes orders and reads `/actuator/metrics` (SPEC-0098) |
| `OMS_LOAD_OPS_TOKEN` | (unset) | an `oms-ops` token obtained elsewhere, used instead of the ops client |
| `OMS_LOAD_RUN_LABEL` | (unset) | the run's label in the report, e.g. `500-run1`; a label ending in `warmup` marks a discarded warm-up |
| `OMS_LOAD_SIMULATOR_URL` | `http://localhost:8094` | the exchange simulator whose `/actuator/metrics` is read |
| `OMS_LOAD_MIMIR_URL` | `http://localhost:9009/prometheus` | the Mimir the SLA histograms are read from |
| `OMS_LOAD_SAMPLE_MS` | 500 | how often the hops' backlogs are sampled |
| `OMS_LOAD_RETENTION` | `true` | `false` skips the retention pass that closes every order after the run |
| `OMS_LOAD_KAFKA_BOOTSTRAP` | `localhost:9092` | the broker the lag is read from |
| `OMS_LOAD_SIM_GROUP` / `OMS_LOAD_ORDERS_TOPIC` | `exchange-simulator` / `oms_orders` | the simulator's consumer group and input topic |
| `OMS_LOAD_CORE_GROUP` / `OMS_LOAD_COMMANDS_TOPIC` | `orders-group` / `commands` | oms-core's command consumer group and input topic |
| `OMS_LOAD_SUMMARY` | (unset) | comma-separated `.json` reports: runs `LoadBaselineSummaryRunnerTest` over them |

Tokens are never written to a report.

```bash
docker compose up -d --build oms-core exchange-simulator
cd oms-core && OMS_LOAD_SUITE=true ./gradlew test --tests 'org.example.oms.load.LoadSuiteRunnerTest'
```

**Taking a baseline (SPEC-0101).** Run it on a quiet machine, with no other session building or
running containers, and for each order count:
1. Commit and push the build to be measured. `git fetch`, then `git status` must show a clean
   tree on `origin/main`.
2. Start a fresh stack with images built after that commit:
   `docker compose down -v && docker compose build --no-cache oms-core exchange-simulator && SIMULATOR_FILL_MODEL=fixed docker compose up -d`.
   Wait until oms-core's and the simulator's `/actuator/health` are `UP`.
3. Run the suite four times with `OMS_LOAD_SUITE=true OMS_LOAD_ORDERS=<n> OMS_LOAD_CONCURRENCY=8 OMS_LOAD_FILL_SLICES=1 OMS_LOAD_RETENTION=false`:
   - first with `OMS_LOAD_RUN_LABEL=<n>-warmup` (discarded);
   - then with `<n>-run1`, `<n>-run2` and `<n>-run3`.

   A run the report marks invalid is relabelled `<n>-runN-invalid`, kept, and repeated.
4. Summarise the three measured runs:
   `OMS_LOAD_SUMMARY=<three .json paths> ./gradlew test --tests 'org.example.oms.load.LoadBaselineSummaryRunnerTest'`.

**Comparing runs.** The numbers depend on the machine. Compare a run only with a baseline of the
same shape (orders, concurrency, fill slices) taken on the same host, with the stack freshly
started.

## 9. Limitations

- **No order book or matching.** Orders never trade against each other, and resting orders never
  fill later. In the random fill model, prices scatter around the reference rather than walking a
  book.
- **Fills are planned at acceptance.** A replace that raises the quantity while fills are still
  running leaves the extra quantity resting once the plan ends.
- **In-memory state.** After a restart, or once more than `max-tracked-orders` newer orders have
  been seen, resting orders are forgotten, and cancel requests for them are refused as
  `Unknown order`.
- **No FIX session layer.** Only FIX semantics are modelled; there is no tag=value encoding,
  sequence numbers or session.
- **Not covered:** busts and corrections, DAY/GTD expiry (oms-core expires orders), and FOK. Other TIFs behave
  like DAY.

## 10. Related Documents

- [Order Lifecycle](../../domain/concepts/order-lifecycle.md): states, the cancel request flow (§4.9.1) and event types
  (§10.1)
- [Execution Reporting](../../domain/concepts/execution-reporting.md): ExecType → OMS command mapping (§2.2)
- `oms-exchange-simulator/README.md`: build and run
