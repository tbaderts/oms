# oms-exchange-simulator

**A simulated stock exchange for development, demos and load runs.** It reads the market orders
oms-core publishes to Kafka and answers the way a venue would, with FIX semantics: it acknowledges,
fills, rejects or cancels each order, and confirms or refuses cancel and replace requests.

| | |
| --- | --- |
| HTTP port | `8094` |
| HTTP API | `/api/simulator/instructions`, for tests and off by default; orders arrive through Kafka |
| Stack | Java 25, Spring Boot 4.1, Spring Kafka, Avro |
| Talks to | Kafka + Schema Registry (in and out), oms-price-service (reference prices) |
| Package | `org.omslab.simulator` |

## Purpose

The OMS has no market connectivity. Without something on the other side, an order would stay in
UNACK forever, and acks, fills, rejects and cancels could only be tested by sending each command by
hand. The simulator plays the venue so that the whole order lifecycle runs end to end:

- in the blotter;
- in the integration tests;
- under the load suite.

It talks to oms-core only through Kafka and the shared contracts in [oms-contracts](../oms-contracts/),
exactly as a real venue adapter would. To test against a real venue, switch it off.

## Architecture

![oms-exchange-simulator architecture](docs/images/simulator-architecture.svg)

- **`OrderMessageListener`** consumes `oms_orders`.
  - It works only orders whose `leg` is MKT: a standalone market order, or one placed from a client
    order. Client orders stay inside the OMS.
  - It reacts to three triggers: a new order in UNACK, a cancel request (`cancelState` PCXL) and a
    replace request (PMOD). Everything else, including the OMS's echoes of the simulator's own
    answers, is ignored, so a redelivered message triggers nothing.
- **`ExchangeEngine`** runs on one thread and keeps the orders it is working in memory, up to
  100,000 of them. `OrderEvaluator` decides each new order, and `FillSlicer` spreads its fills over
  time.
- **`CommandGateway`** sends the answers to `commands`, keyed by orderId, so oms-core applies an
  order's ack before its fills.
  - Each fill's execId is a ULID derived from the order id and fill number. A redelivered order
    repeats its execIds, so oms-core refuses the duplicates.
  - Each answer's `commandId` is derived from the OMS event it answers (for example
    `<orderId>-ACK-<version>`), and a fill's from its execId (`FILL-<execId>`), so a replayed
    request cannot be applied twice, even across restarts.
- **`ReferencePriceService`** gives each symbol one reference price: the price market orders fill
  at, and the price limit orders are checked against. It looks in three places, in order:
  1. its 5-minute cache;
  2. [oms-price-service](../oms-price-service/);
  3. the static prices in `application.yml`.

  A symbol none of them prices is rejected.

| FIX message from the venue | Command sent to oms-core on `commands` |
| --- | --- |
| ExecutionReport ExecType=0 (New) | `OrderAcceptCmd` |
| ExecutionReport ExecType=F (Trade) | `ExecutionCreateCmd`, with a deterministic ULID execId per fill |
| ExecutionReport ExecType=8 (Rejected) | `OrderRejectCmd`; its text becomes the order's `rejectReason` |
| ExecutionReport ExecType=4 (Canceled) | `OrderCancelCmd` |
| ExecutionReport ExecType=5 (Replaced) | `OrderReplaceCmd` |
| OrderCancelReject (35=9) | `OrderCancelRejectCmd` |

## Core features

- **Order economics.**
  - **Market orders** fill at the reference price.
  - **Marketable limit orders** fill at the reference price.
  - **Passive limit orders** (a buy below or a sell above the reference) rest LIVE until they are
    cancelled, replaced or expired by oms-core.
  - **An IOC that is not marketable** is accepted and then cancelled.
- **Venue rules for limit prices.**
  - **Tick size** (Reg NMS Rule 612): a price of 1.00 or more must be in whole cents.
  - **Price collar** (NYSE Limit Order Price Protection): 10 % for a reference up to 25.00, 5 % up
    to 50.00, 3 % above. Only the aggressive side is collared.
- **Partial fills** (SPEC-0124). `SIMULATOR_FILL_MODEL` chooses how a marketable order trades:
  - **`fixed`**, the application default: `SIMULATOR_FILL_SLICES` equal slices at the reference
    price, `SIMULATOR_FILL_DELAY` apart. It is exact, which the tests and the load suite rely on.
  - **`random`**, the compose default, behaves like an exchange:
    - **Count:** 1 to `SIMULATOR_MAX_FILLS` executions.
    - **Sizes:** all but the last are whole round lots (`SIMULATOR_ROUND_LOT`), and an odd-lot
      order fills at once.
    - **Prices:** up to `SIMULATOR_PRICE_TICKS` ticks around the reference, never through a limit.
    - **Timing:** random gaps between `SIMULATOR_FILL_DELAY_MIN` and `SIMULATOR_FILL_DELAY_MAX`.
    - **Seed:** `SIMULATOR_FILL_SEED` makes a run repeatable.
- **Cancel and replace.**
  - A cancel request for open quantity is confirmed, and any remaining fills are dropped.
  - A replace request is confirmed if the new quantity is at least what has already filled.
  - A request that comes too late, or names an unknown order, is refused with
    `OrderCancelRejectCmd`.
- **Instructions for one order** (SPEC-0200). With `SIMULATOR_CONTROL_API_ENABLED=true`, as in compose, a test tells the
  venue beforehand to reject, delay, partly fill or cancel a given order, or to answer it wrongly (SPEC-0202). The fields are in
  [Exchange Simulator](../oms-knowledge-base/architecture/context/exchange-simulator.md#45-instructions-for-one-order).
- **Live or end-of-day prices.** These come from oms-price-service when
  `SIMULATOR_PRICE_SERVICE_URL` is set. The simulator has no market data key of its own.
- **Observability.**
  - Metrics: `simulator_*` counters, and `simulator_reference_price_lookups{source, outcome}`.
    A rising `source="STATIC",outcome="UNREACHABLE"` means the price service is down.
  - Trace context crosses the simulator through Kafka observation.
  - Every log line about an order carries `orderId`.
  - All of it goes over OTLP to Grafana Alloy.

**Not modelled:**

- an order book or matching, so resting orders never fill later;
- a replace that raises the quantity mid-fill: fills are planned at acceptance, so the extra
  quantity rests once the plan ends;
- a FIX session layer;
- busts and corrections;
- FOK.

State is in memory: after a restart, resting orders are forgotten, and cancel requests for them are
refused as `Unknown order`.

## Run

With the rest of the stack, from the repository root:

```bash
./gradlew bootJarAll                                   # first: the images copy the jars
docker compose up -d --build                           # everything
(cd oms-exchange-simulator && ./gradlew bootJar)       # before a rebuild: the new jar
docker compose up -d --build exchange-simulator        # rebuild only the simulator
```

oms-core must run with `KAFKA_ENABLED=true` (compose sets it), so that it publishes orders and
consumes commands. Then create an order (see `oms-core/rest.http`):

| Order | Ends |
| --- | --- |
| AAPL, MARKET | FILLED at the price service's price |
| ZZZZ, MARKET | REJ, `Unknown symbol ZZZZ` |
| AAPL, LIMIT BUY 165 (reference 170.00) | rests LIVE; a cancel request ends it CXL |
| AAPL, LIMIT BUY 175.11 | REJ, outside the collar |
| AAPL, LIMIT BUY 170.005 | REJ, not a whole tick |

Standalone, against Kafka and the Schema Registry on localhost:

```bash
KAFKA_AUTO_REGISTER_SCHEMAS=true ./gradlew bootRun
./gradlew check        # unit tests and Kafka integration tests (needs Docker)
```

The simulator does not register Avro schemas by default. Standalone, either set
`KAFKA_AUTO_REGISTER_SCHEMAS=true` as above or run `./gradlew registerSchemas` in oms-contracts
first. Docker compose sets the variable.

## Configuration

| Property | Env var | Default |
| --- | --- | --- |
| `server.port` | `SERVER_PORT` | `8094` |
| `spring.kafka.bootstrap-servers` | `KAFKA_BROKERS` | `localhost:9092` |
| schema registry URL | `REGISTRY_URL` | `http://localhost:8081` |
| `simulator.price-service.url` | `SIMULATOR_PRICE_SERVICE_URL` | none: static prices only (compose: `http://price-service:8098`) |
| `simulator.quote-ttl` | `SIMULATOR_QUOTE_TTL` | `5m` |
| `simulator.provider-backoff` | `SIMULATOR_PROVIDER_BACKOFF` | `60s` |
| `simulator.reference-prices.<SYMBOL>` | — | AAPL 170.00, MSFT 420.00, IBM 250.00, NVDA 120.00, INTC 86.96 |
| `simulator.price-collar.tiers` / `.default-percent` | — | 10 % up to 25.00, 5 % up to 50.00; 3 % above |
| `simulator.fill-model` | `SIMULATOR_FILL_MODEL` | `fixed` (compose: `random`) |
| `simulator.fill-slices` | `SIMULATOR_FILL_SLICES` | `1` (fixed model) |
| `simulator.fill-delay` | `SIMULATOR_FILL_DELAY` | `0ms` (fixed model) |
| `simulator.random-fills.max-fills` | `SIMULATOR_MAX_FILLS` | `6` |
| `simulator.random-fills.round-lot` | `SIMULATOR_ROUND_LOT` | `100` |
| `simulator.random-fills.min-delay` / `.max-delay` | `SIMULATOR_FILL_DELAY_MIN` / `SIMULATOR_FILL_DELAY_MAX` | `50ms` / `500ms` |
| `simulator.random-fills.price-ticks` | `SIMULATOR_PRICE_TICKS` | `2` |
| `simulator.random-fills.seed` | `SIMULATOR_FILL_SEED` | empty (a different run each time) |
| `simulator.control-api.enabled` | `SIMULATOR_CONTROL_API_ENABLED` | `false` (compose: `true`) |
| `simulator.last-mkt` | `SIMULATOR_LAST_MKT` | `XSIM` |
| `simulator.order-topic` | `ORDER_TOPIC` | `oms_orders` |
| `simulator.command-topic` | `COMMAND_TOPIC` | `commands` |
| `simulator.max-tracked-orders` | — | `100000` (the oldest orders are forgotten beyond this) |
| consumer group | `SIMULATOR_GROUP_ID` | `exchange-simulator` |
| `spring.kafka.consumer.auto-offset-reset` | `SIMULATOR_OFFSET_RESET` | `latest` (a new group does not replay order history) |
| OTLP export | `OTLP_EXPORT_ENABLED` / `OTLP_ENDPOINT` | `false` / `http://localhost:4318` |

## Further reading

- [Exchange simulator](../oms-knowledge-base/architecture/context/exchange-simulator.md): triggers,
  order economics, the load suite, limitations
- [Exchange simulation capability](../oms-knowledge-base/capabilities/exchange-simulation.md)
- [Price service](../oms-knowledge-base/architecture/context/price-service.md)
