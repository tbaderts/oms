---
aliases: [architecture/exchange-simulator, oms-concepts/exchange-simulator]
type: Component
title: "Exchange Simulator"
description: "The simulated venue: which order messages it answers with accept, fill, reject, cancel or replace commands, how it prices and splits fills, its settings, metrics and limits."
tags: [component, exchange-simulator, fix, kafka, testing]
status: stable
updated: "2027-01-02T08:11:41Z"
component: "exchange-simulator"
generated: { by: claude-code/claude-opus-5-5, at: "2026-11-25T12:00:00Z" }
sources:
  - resource: "repo:oms-exchange-simulator/src/main/java/org/omslab/simulator/ExchangeSimulatorApplication.java"
  - resource: "repo:oms-exchange-simulator/src/main/resources/application.yml"
  - resource: "repo:oms-exchange-simulator/src/main/java/org/omslab/simulator/engine/LimitPriceRules.java"
  - resource: "repo:oms-exchange-simulator/src/main/java/org/omslab/simulator/engine/RandomFillPlanner.java"
  - resource: "repo:oms-exchange-simulator/src/main/java/org/omslab/simulator/engine/ExchangeEngine.java"
  - resource: "repo:oms-exchange-simulator/src/main/java/org/omslab/simulator/marketdata/ReferencePriceService.java"
  - resource: "repo:oms-exchange-simulator/src/main/java/org/omslab/simulator/marketdata/PriceServiceQuoteClient.java"
  - resource: "repo:oms-exchange-simulator/src/main/java/org/omslab/simulator/kafka/errors/KafkaErrorHandlingConfig.java"
  - resource: "repo:oms-exchange-simulator/src/main/java/org/omslab/simulator/kafka/CommandGateway.java"
  - resource: "repo:oms-contracts/src/main/openapi/oms-simulator-api.yml"
  - resource: "repo:oms-exchange-simulator/src/main/java/org/omslab/simulator/api/VenueInstructionController.java"
  - resource: "repo:oms-exchange-simulator/src/test/java/org/omslab/simulator/engine/ExchangeEngineInstructionTest.java"
  - resource: "repo:oms-exchange-simulator/src/test/java/org/omslab/simulator/engine/ExchangeEngineTest.java"
  - resource: "repo:oms-exchange-simulator/src/test/java/org/omslab/simulator/engine/ExchangeEngineReplaceTest.java"
  - resource: "repo:oms-exchange-simulator/src/test/java/org/omslab/simulator/engine/ExchangeEngineLegTest.java"
relations:
  dependsOn:
    - /architecture/context/oms-contracts.md
    - /architecture/context/oms-core.md
    - /architecture/context/price-service.md
---
# Exchange Simulator

`oms-exchange-simulator` (port 8094) plays the venue. It reads the OMS's order stream and answers each
market order the way an exchange does, so that the whole order lifecycle runs end to end without a
real market. What it offers is in [Exchange Simulation](../../capabilities/exchange-simulation.md);
its place among the services is in the [C4 Model](c4-model.md).

## 1. Role in the OMS

The simulator is a separate service. It talks to oms-core only through Kafka and the shared contracts,
exactly as a real venue adapter will. A test can tell it how to answer a given order through a small
[control API](#45-instructions-for-one-order), which is off by default. To test against a real venue, switch it off
([Market Adapter](market-adapter.md)).

**It works market orders only.** An `OrderMessage` counts when its `leg` is MKT: a standalone market
order, or one placed from a client order. A client order (`leg` CLI) stays in the OMS. Its messages,
and those without a leg, are ignored: no accept, fill or cancel reject (`ExchangeEngineLegTest`).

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
| ExecutionReport ExecType=F (Trade) | `ExecutionCreateCmd`, execType `F`, execId a deterministic ULID per fill |
| ExecutionReport ExecType=8 (Rejected) | `OrderRejectCmd`; its `text` reason lands in the order's `rejectReason` |
| ExecutionReport ExecType=4 (Canceled) | `OrderCancelCmd` |
| ExecutionReport ExecType=5 (Replaced) | `OrderReplaceCmd` |
| OrderCancelReject (35=9) | `OrderCancelRejectCmd`; its `text` reason lands in the order's `rejectReason`. On an order in PMOD it refuses the replace |

All commands are keyed by orderId, so one order's commands share a partition and oms-core applies
them in the order sent: the ack is always processed before the fills.

## 3. Triggers

The simulator sees every update the OMS publishes, including the echoes of its own answers. It answers
exactly three triggers (`ExchangeEngine`):

1. **New order:** the first message for an order id, with `state` UNACK and no cancel or replace
   pending. It is accepted or rejected, then filled if it is marketable.
2. **Cancel request:** `cancelState` changes to PCXL compared with the last message seen for that
   order.
3. **Replace request:** `cancelState` changes to PMOD, with the new values in `pendingOrderQty` and
   `pendingPrice`.

A cancel or replace request for an order the simulator does not know is refused with
`Unknown order`. A message that shows the order finished in the OMS (FILLED, CXL, REJ, EXP or CLOSED)
gets no answer, but stops fills that are still scheduled. Everything else is ignored, so a redelivered
order or a repeated PCXL message triggers nothing.

### Command ids of the answers

Every answer carries a stable `commandId`, so oms-core recognises a repeated answer:

| Answer | `commandId` |
|---|---|
| Accept, reject, cancel, replace, cancel reject | `<orderId>-ACK-`, `-REJ-`, `-CXL-`, `-REPL-` or `-CXLREJ-`, then the id of the OMS event it answers |
| Fill | `FILL-<execId>`; the `execId` is derived from the order and the number of the fill |
| Answer to a message without an event id | a random UUID (fills excepted) |

The ids come from the OMS event, not from a counter, so they survive a restart of the simulator. How
oms-core uses them is in [Idempotence](../concepts/idempotence.md).

### Replays after a simulator restart

When Kafka replays a new order after a restart, the simulator accepts it again under the same id.
oms-core acknowledges the repeated accept as a duplicate. The fills depend on the fill model:
- **`fixed`:** the plan is the same, so every fill is a duplicate.
- **`random`:** the simulator draws a new plan. A fill number that oms-core already has is a
  duplicate only with the same quantity and price. With others it is a
  [conflict](../concepts/idempotence.md#same-id-other-content): dead-lettered, and it holds the order tree. A
  further one is new: it is applied, or dead-lettered when it exceeds the open quantity. An order interrupted between two fills can end underfilled or held.
- **Changed reference price:** the repeated accept can become a reject. It has an id of its own, so it is
  no duplicate. An order that is still LIVE becomes REJ. On a finished order the reject is refused,
  dead-lettered, and holds the order tree
  ([runbook](../../infrastructure/observability.md#a-refused-fact-of-the-venue)).

## 4. Order Economics

Each symbol has one **reference price**: the price marketable quantity fills at and limit prices
are checked against. There is no order book, bid or ask.

### 4.1 Reference prices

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

The simulator has no market data provider and no key of its own.

### 4.2 Limit price checks

Only MARKET and LIMIT orders with side BUY, SELL or SELL_SHORT are accepted; any other type or side is
rejected.

A limit order is checked against the reference price before it is accepted (`LimitPriceRules`):
- **Tick:** the price must be a whole number of ticks: 0.01 from one dollar up, 0.0001 below.
- **Collar:** a buy priced further above the reference, or a sell further below it, than the collar
  allows is rejected. The collar is 10% for reference prices up to 25.00, 5% up to 50.00 and 3% above.
  An order priced on the passive side is not collared; it rests.

A limit order is marketable when a buy is priced at or above the reference, or a sell at or below it.
Marketable quantity fills around the reference, not at the limit. An IOC order that is not marketable
is cancelled at once.

### 4.3 Fill models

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

### 4.4 Cancels and replaces

A cancel request for an order with open quantity cancels it. If a fill sequence is still running,
the remaining executions are dropped. A cancel request for a filled, cancelled, rejected or unknown
order is refused (`Too late to cancel` / `Unknown order`).

A replace request for an open order whose pending quantity, if any, is at least what it
has filled is confirmed: the open quantity becomes the pending quantity less the filled, and slices
already scheduled never fill beyond it. A price change affects only later evaluations. A replace
request for an order with nothing open, a pending quantity below its filled quantity, or an unknown
order is refused (`Too late to replace` / `Unknown order`). A market order placed from a client order
receives its client's price change this way.

### 4.5 Instructions for one order

With `simulator.control-api.enabled`, a test decides what the venue does with one order
([FR-103](../../capabilities/functional-requirements/FR-103-instruct-the-venue.md)). It leaves the instruction
**before** it creates the order, because the venue answers within milliseconds. The order is named by its
`sessionId` and `clOrdId`; a market order placed from a client order has the client's `clOrdId` with `-1`, `-2`
and so on.

```bash
curl -i localhost:8094/api/simulator/instructions -H 'Content-Type: application/json' \
  -d '{"sessionId":"OMS-UI","clOrdId":"my-order-1","fillQty":100,"cancelRest":true}'
```

| Field | What the venue does |
|---|---|
| `rejectReason` | Rejects the order with this text. Goes with neither `fillQty` nor `cancelRest` |
| `fillQty` | Accepts, fills this much in one execution at the reference price, and leaves the rest open. 0 fills nothing; more than the order fills it completely |
| `cancelRest` | After that fill, cancels the rest without a request. Needs `fillQty` |
| `delayMs` | Waits this long, at most 60 s, before it answers. Alone or with any of the others |
| `fault` | Gives a wrong answer, see below |
| `correctedQty` | The quantity after the correction. Needed by `CORRECT_FILL`, refused otherwise |

A `fault` makes the venue misbehave, so that a test sees what the OMS makes of it:

| `fault` | What the venue does | What oms-core does |
|---|---|---|
| `REPEAT_ANSWERS` | Sends every answer twice, with the same ids | Applies each once |
| `LOSE_ACCEPT` | Accepts the order without saying so | The fills are refused and kept as dead letters |
| `LOSE_FILL` | Fills the order without saying so | The order stays LIVE; a cancel request is refused as too late |
| `FILL_BEFORE_ACCEPT` | Sends the fill first | Refuses the fill, and then holds the accept; both wait for a redrive |
| `OVERFILL` | Reports one fill of twice the order's quantity | Refuses it and holds the order |
| `BUST_FILL` | Busts the fill right after it | Takes the fill off; a filled order is LIVE again |
| `CORRECT_FILL` | Corrects the quantity of the fill to `correctedQty` right after it | Replaces the fill |

- **With other fields:** every fault goes with `delayMs`. Only `REPEAT_ANSWERS` goes with `rejectReason` or `cancelRest`.
  `OVERFILL` takes no `fillQty`.
- **How much is filled:** without `fillQty` the whole order, in one execution. Only `REPEAT_ANSWERS` and `LOSE_ACCEPT` follow the
  fill model then.
- **No fill, no fault:** an order that the venue rejects or does not fill is answered as usual.
- **After a bust or a correction** the venue refuses every cancel request for the order.
- **A refused answer** is a dead letter that holds the order until someone acts:
  [A refused fact of the venue](../../infrastructure/observability.md#a-refused-fact-of-the-venue).

- **Answers of the API:** 204 when it is kept; 400 for an instruction the venue could not follow; 409 when the venue has
  already received the order; 404 for every path when the API is off; 500 when the venue does not answer within 10 s, and
  then the instruction is not kept.
- **Used once,** by the first order with that name. A second instruction for the same order replaces an unused one.
  `GET /api/simulator/instructions` lists the unused ones. At most 1,000 are kept; the oldest is dropped first.
- **The venue's own rules come first.** It still rejects an unknown symbol or a price outside the collar with its own
  reason, and a limit order that cannot trade gets no fill. An immediate-or-cancel order never keeps a rest open.
- **During a delay** other orders are answered as usual. If the OMS finishes the waiting order first, for example because it
  expires, the venue never answers it. A cancel request that arrives meanwhile is answered after the accept and the fill.
- **No login.** Turn the API on only where everyone who reaches port 8094 may steer the venue.

## 5. Configuration of the simulator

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
| `simulator.control-api.enabled` | `SIMULATOR_CONTROL_API_ENABLED` | false (compose: true): the [control API](#45-instructions-for-one-order) |
| `simulator.last-mkt` | `SIMULATOR_LAST_MKT` | XSIM |
| `simulator.order-topic` | `ORDER_TOPIC` | oms_orders |
| `simulator.command-topic` | `COMMAND_TOPIC` | commands |
| `simulator.max-tracked-orders` | — | 100000 (oldest orders are forgotten beyond this) |
| `spring.kafka.consumer.auto-offset-reset` | `SIMULATOR_OFFSET_RESET` | latest (a new group does not replay order history) |
| `kafka.error-policy.retry-for` | `KAFKA_RETRY_FOR` | PT2M |
| `kafka.error-policy.initial-interval` / `.max-interval` | `KAFKA_RETRY_INITIAL` / `KAFKA_RETRY_MAX` | PT0.5S / PT30S |
| `kafka.topics.replication-factor` | `KAFKA_TOPIC_REPLICATION_FACTOR` | 1 (for the dead-letter topics it creates) |

### Kafka failures of the simulator

The simulator follows the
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

## 6. Running the simulator

```bash
./gradlew buildAll        # the images copy the jars from build/libs, so build them first
docker compose up -d --build oms-core price-service exchange-simulator
```

oms-core must run with `KAFKA_ENABLED=true`. Then create an order (see `oms-core/rest.http`):

- symbol AAPL, MARKET: ends FILLED, at the price service's price for it: its live price with a key, else its last end-of-day close (170.00 from the seed);
- any other active instrument the price service prices (e.g. GOOGL with a key), MARKET: ends FILLED;
- symbol ZZZZ: oms-core refuses the create with 400 (`Unknown or inactive instrument`), so no order exists;
- LIMIT on an active instrument that has no price anywhere (e.g. ADBE without a key or a stored close): ends REJ
  (`Unknown symbol ADBE`). oms-core refuses a MARKET order for it, because it has no price for the limits;
- LIMIT BUY 165 on AAPL at 170.00 (no key): rests LIVE. Send `OrderCancelRequestCmd` for it and it ends CXL;
- LIMIT BUY 175.11 on AAPL at 170.00: ends REJ (collar); 170.005 ends REJ (tick).

To use live prices, put `ALPHAVANTAGE_API_KEY=<key>` in the root `.env`; compose passes it to the
price service only.

## 7. Metrics and logs of the simulator

- Counters in Mimir: `simulator_orders_received`, `simulator_acks`, `simulator_executions`,
  `simulator_rejects`, `simulator_cancels`, `simulator_cancel_rejects`, `simulator_replaces`, and
  `simulator_instructions_used` for orders that took an instruction. `simulator_faults{fault}` counts those with a fault.
  Their current values are at `http://localhost:8094/actuator/metrics/{name}`, with dots
  in the name (`simulator.orders.received`).
- `simulator_reference_price_lookups{source, outcome}`, one per reference price
  lookup. `source` says where the price came from: `CACHE`, `PRICE_SERVICE`, `STATIC`, or `NONE`
  (rejected as unknown). `outcome` is `FOUND` when the price service's price was used, otherwise why
  it was not: `NOT_FOUND`, `NOT_CONFIGURED` or `UNREACHABLE`. A rising
  `source="STATIC",outcome="UNREACHABLE"` means the price service is down. The provider's own quota is
  watched on the price service (`oms_price_provider_budget_remaining`).
- The log lines of the listener and the engine about an order carry `orderId` in the MDC. The ERROR line of a dead-lettered
  command names the order in its text only.
- Kafka observation is enabled on the template and the listener, so trace context crosses the
  simulator.
- `kafka_dead_letters{service="oms-exchange-simulator"}` counts dead letters by topic, side
  and exception; `kafka_dead_letters_failed` counts dead letters that could not be written.

The load suite, which measures the OMS with this simulator as the venue, is described in
[Performance Measurements](../performance-measurements.md#load-suite). It needs the `fixed` fill model.

## 8. Limitations of the simulator

- **No order book or matching.** Orders never trade against each other, and resting orders never
  fill later. In the random fill model, prices scatter around the reference rather than walking a
  book.
- **Fills are planned at acceptance.** A replace that raises the quantity while fills are still
  running leaves the extra quantity resting once the plan ends.
- **In-memory state.** After a restart, or once more than `max-tracked-orders` newer orders have
  been seen, resting orders are forgotten, and cancel requests for them are refused as
  `Unknown order`. Unused instructions are lost, and an order whose answer was delayed stays UNACK until
  oms-core expires it.
- **No FIX session layer.** Only FIX semantics are modelled; there is no tag=value encoding,
  sequence numbers or session.
- **Busts and corrections** only when a [test asks for one](#45-instructions-for-one-order).
- **Not covered:** DAY/GTD expiry (oms-core expires orders), and FOK. Other TIFs behave
  like DAY.

## Related documents

- [Order Lifecycle](../../domain/concepts/order-lifecycle.md): states, and the cancel and replace
  requests with their answers
- [Execution Reporting](../../domain/concepts/execution-reporting.md): what a fill means in FIX and in
  the OMS
- `oms-exchange-simulator/README.md`: build and run
