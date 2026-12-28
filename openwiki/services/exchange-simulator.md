---
type: service
title: Exchange Simulator
description: oms-exchange-simulator plays a FIX-style trading venue for development and demos. It reads OMS orders from Kafka, prices them against reference prices from the price service, and answers with accept, fill, reject, cancel and cancel-reject commands on the commands topic. Covers its rules, fill models, configuration and failure behaviour.
tags: [exchange-simulator, venue, kafka, fix, market-data, testing]
sources:
  - id: openwiki-source-b79fbbd921df689b4bbdc82f
    resource: repo://docker-compose.yml
  - id: openwiki-source-54c14dd8084d641f0557db65
    resource: repo://oms-exchange-simulator/README.md
  - id: openwiki-source-c89360f2d78d84a4d4f66239
    resource: repo://oms-exchange-simulator/src/main/java/org/omslab/simulator/engine/CommandSink.java
  - id: openwiki-source-0503bbf4f4801c811d909df4
    resource: repo://oms-exchange-simulator/src/main/java/org/omslab/simulator/engine/ExchangeEngine.java
  - id: openwiki-source-486487454940cbf77afd4e05
    resource: repo://oms-exchange-simulator/src/main/java/org/omslab/simulator/engine/FillSlicer.java
  - id: openwiki-source-f54895991feb9fb4c30d93fb
    resource: repo://oms-exchange-simulator/src/main/java/org/omslab/simulator/engine/LimitPriceRules.java
  - id: openwiki-source-3136cc7e8650ded8c0feb262
    resource: repo://oms-exchange-simulator/src/main/java/org/omslab/simulator/engine/OrderEvaluator.java
  - id: openwiki-source-66e0b112396f15ac142b108e
    resource: repo://oms-exchange-simulator/src/main/java/org/omslab/simulator/engine/RandomFillPlanner.java
  - id: openwiki-source-f2e412539b3a770d1170a76a
    resource: repo://oms-exchange-simulator/src/main/java/org/omslab/simulator/kafka/CommandGateway.java
  - id: openwiki-source-053eb7609d94d7c198399b14
    resource: repo://oms-exchange-simulator/src/main/java/org/omslab/simulator/kafka/CommandHeaders.java
  - id: openwiki-source-5b4d11b870fb3199987ffdd6
    resource: repo://oms-exchange-simulator/src/main/java/org/omslab/simulator/marketdata/ReferencePriceService.java
  - id: openwiki-source-cde645e1b3ca03e65aab196c
    resource: repo://oms-exchange-simulator/src/main/resources/application.yml
generated: { by: "claude-code", at: "2026-12-28T18:47:55.067Z" }
verified:
  - by: openwiki/0.11.0
    at: 2026-12-28T18:47:55.067Z
---

# Exchange Simulator

`oms-exchange-simulator` (port **8094**) is a simulated US equity venue. It talks to oms-core **only
through Kafka** and the shared contracts:

- It reads `OrderMessage` from `oms_orders`.
- It answers with bare command records on `commands`.

The simulator is one container in the knowledge base's
[C4 Model](../../oms-knowledge-base/architecture/context/c4-model.md). Its components:

```mermaid
flowchart LR
  ord(["Kafka oms_orders"]):::topic
  cmd(["Kafka commands"]):::topic
  price["oms-price-service"]:::container
  subgraph api["Messaging in"]
    lis["OrderMessageListener + OrderMessageDecoder"]
  end
  subgraph app["Engine (one thread)"]
    eng["ExchangeEngine in-memory SimOrder map"]
    eval["OrderEvaluator LimitPriceRules"]
    slice["FillPlanner fixed or random"]
    ref["ReferencePriceService"]
  end
  subgraph out["Messaging out"]
    gw["CommandGateway CommandHeaders"]
    dlt["CommandDeadLetterPublisher"]
  end
  ord --"OrderMessage (Avro bytes)" --> lis
  lis --"enqueue" --> eng
  eng --> eval & slice
  eval --> ref
  ref --"REST GET /api/market-data/quotes/{symbol}" --> price
  eng --"CommandSink" --> gw
  gw --"OrderAcceptCmd, ExecutionCreateCmd, OrderRejectCmd, OrderCancelCmd, OrderCancelRejectCmd, OrderReplaceCmd" --> cmd
  gw -."failed send" .-> dlt

  classDef container fill:#438dd5,stroke:#2e6295,color:#fff
  classDef topic fill:#f5a623,stroke:#b87a14,color:#000
```

The listener only enqueues; all decisions happen on the engine thread, and all output leaves through
the gateway, so the engine itself never touches Kafka.

oms-core must run with `KAFKA_ENABLED=true` for the loop to work. The command processing on the oms-core
side is described in [Order Lifecycle and Execution Processing](../oms-core/order-and-execution-flows.md).

| Venue event (FIX) | Command sent to oms-core |
|---|---|
| ExecutionReport ExecType=0 New | `OrderAcceptCmd` |
| ExecutionReport ExecType=F Trade | `ExecutionCreateCmd` (`execType=F`, `lastMkt` = `simulator.last-mkt`, default `XSIM`) |
| ExecutionReport ExecType=8 Rejected | `OrderRejectCmd` with a reason |
| ExecutionReport ExecType=4 Canceled | `OrderCancelCmd` |
| OrderCancelReject (35=9) | `OrderCancelRejectCmd` (also the refusal of a replace: "Too late to replace") |
| ExecutionReport ExecType=5 Replaced | `OrderReplaceCmd` (SPEC-0023) |

## What triggers it

`OrderMessageListener` decodes each record (raw bytes through `OrderMessageDecoder`, so a dead letter
keeps the original bytes) and enqueues it on `ExchangeEngine`. The engine runs on **one thread**,
like a real matching engine, so each order's events are handled strictly in sequence.

**It works market orders only** (SPEC-0022). A message whose `leg` is not `MKT` (a client order, or a
producer that predates legs) is ignored: client orders stay in the OMS, and their market orders
arrive here as their own messages. For a market order it reacts to only three things:

1. **The first sight of an order in state UNACK.** This is treated as a NewOrderSingle. The order is
   evaluated and then rejected, or acknowledged and then filled, rested, or cancelled if it is IOC.
2. **A change of the order's cancel state to PCXL.** This is treated as an OrderCancelRequest. Open
   quantity is cancelled. Otherwise the request is refused with a cancel reject. A cancel request for
   an order the engine does not know is refused as `Unknown order`.
3. **A change of the cancel state to PMOD.** This is an OrderCancelReplaceRequest (SPEC-0023). An
   open order whose `pendingOrderQty`, if any, is at least what it has filled is replaced: its open
   quantity follows the new quantity and an `OrderReplaceCmd` goes back. Otherwise it answers with a
   cancel reject, which oms-core reads as a replace reject. A new price only affects later
   evaluations, and fills already scheduled are capped at the new open quantity.

Once oms-core reports an order in a final state (filled, cancelled, rejected, expired, closed),
the engine stops working it, and no scheduled fill follows. Everything else in the stream is ignored, including oms-core republishing the order after applying
the engine's own answers. That is what makes the engine idempotent against redelivery and its own
echoes. State is held **in memory only**, capped at `simulator.max-tracked-orders` (100 000, oldest
forgotten). After a restart, cancel requests for earlier orders are refused.

## Evaluation rules

`OrderEvaluator` decides, and never throws. Anything it cannot trade becomes a reject with a reason,
because a real venue answers every order.

- **MARKET** orders are always marketable.
- **LIMIT** buy orders are marketable at or above the reference price. Sell orders are marketable
  at or below it.
- Marketable quantity **fills at the reference price**, or a few ticks around it in the random fill
  model, and never through a limit. A limit better than the reference therefore gets price improvement.
- **Tick size (Reg NMS Rule 612).** A limit of 1.00 or more must be in whole cents. Below 1.00, steps
  of 0.0001 are allowed. Off-tick prices are rejected.
- **Price collar** (after NYSE Limit Order Price Protection). A buy more than the tier's percentage
  above the reference, or a sell that far below, is rejected. The default tiers are 10 % up to a
  25.00 reference, 5 % up to 50.00, and 3 % above. The passive side is not collared: such an order
  just rests until it is cancelled.
- A non-marketable **IOC** order is cancelled immediately ("IOC order not marketable").

The tick and collar rules are pure functions in `LimitPriceRules`.

## Fills

`FillPlanner` decides how a marketable order is split into executions (SPEC-0124). `SIMULATOR_FILL_MODEL`
selects the plan:

| Model | Executions | Used for |
|---|---|---|
| `fixed` (default of the service) | `SIMULATOR_FILL_SLICES` equal slices at the reference price, `SIMULATOR_FILL_DELAY` apart | Tests and load runs, which need an exact number of fills |
| `random` (default in compose) | 1 to 6 executions in round lots of 100, 50 to 500 ms apart, up to 2 ticks either side of the reference | Demos, because it looks like an exchange |

- In the fixed model, `FillSlicer` gives the first slices `floor(qty/n)` whole units and the last one the
  remainder, so 100 in three slices is 33, 33, 34. There is never a zero slice.
- In the random model, an order smaller than one round lot fills at once. `SIMULATOR_MAX_FILLS`,
  `SIMULATOR_ROUND_LOT`, `SIMULATOR_FILL_DELAY_MIN`, `SIMULATOR_FILL_DELAY_MAX` and
  `SIMULATOR_PRICE_TICKS` change the spread. `SIMULATOR_FILL_SEED` repeats a run exactly.
- Quantities have scale 8. Filling stops as soon as the order is cancelled or finished.

## Reference prices

`ReferencePriceService` looks prices up in this order:

1. Its cache.
2. The **price service**, `GET {simulator.price-service.url}/api/market-data/quotes/{symbol}`
   (SPEC-0079). The answer is a live quote or the last end-of-day close.
3. The static `simulator.reference-prices` map: AAPL 170.00, MSFT 420.00, IBM 250.00, NVDA 120.00,
   INTC 86.96.

How the cache and fallback behave:

- Price-service answers, including "no quote", are cached for `simulator.quote-ttl` (5 min).
  Fallbacks are not cached.
- After an outage, the price service is left alone for `simulator.provider-backoff` (60 s). Lookups
  run on the engine thread, so this limits a dead price service to one read timeout per back-off
  period.
- Without a configured URL, only static prices are used. A symbol the price service has no price for
  falls back to the static map, so demo symbols stay tradable.

See [Price Service](price-service.md).

## Sending answers

`CommandGateway` publishes each answer as the bare Avro command record under its own subject
(`TopicRecordNameStrategy`). Its `CommandHeader` is built from the message it answers (`Cause`):

- **Correlation:** the root order id, or the order id if the order has no root.
- **Causation:** `orderId:eventId`.
- **commandId:** on every answer (SPEC-0151). A fill has `FILL-<execId>`. Every other answer has
  `<orderId>-<kind>-<eventId>` (kind `ACK`, `REJ`, `CXL`, `CXLREJ` or `REPL`). The ids are stable across
  replays and simulator restarts, so oms-core's duplicate detection catches re-sends. A fill is also
  unique on `(orderId, execId)` in oms-core.
- **execId:** built by `ExecIds` from the order id, the time of the new-order message and the number of
  the fill, so a redelivered order gets the same ids again (SPEC-0087).

Records are **keyed by orderId**, so one order's commands share a partition and the ack always
precedes the fills. For a market order placed from a client order that is the market order's id,
not the root's; ordering across a tree is then kept by oms-core's root-first lock, not by the
partition. The producer is idempotent with `acks=all`. Sends are asynchronous and never
block the engine thread. A send that fails for good is dead-lettered by
`CommandDeadLetterPublisher`. The gateway never throws.

## Kafka and error handling

- Consumer group `exchange-simulator`, with `auto-offset-reset` **`latest`**
  (`SIMULATOR_OFFSET_RESET`). A new group must not replay the retained order history as new orders.
- Schemas are not auto-registered unless `KAFKA_AUTO_REGISTER_SCHEMAS=true`. Compose sets it.
  Standalone, either set it or run `./gradlew registerSchemas` in oms-contracts.
- The shared error policy applies, with service name `oms-exchange-simulator`. Dead letters go to
  `oms_orders.oms-exchange-simulator.DLT` and `commands.oms-exchange-simulator.DLT`. See
  [Kafka Error Policy and Dead Letters](../integrations/kafka-error-policy-and-dead-letters.md).
- Trace context crosses Kafka in both directions (listener and template observation enabled).

## Metrics

`SimulatorMetrics` counts each kind of answer after it is actually sent: `simulator.orders.received`,
acks, executions, rejects, cancels, cancel rejects and replaces (`simulator.replaces`). These show up as `simulator_*_total`.
Reference-price lookups are counted by source and outcome.

## Running

```bash
cd oms-exchange-simulator
KAFKA_AUTO_REGISTER_SCHEMAS=true ./gradlew bootRun      # standalone against localhost Kafka
./gradlew bootJar && (cd .. && docker compose up -d --build exchange-simulator)
./gradlew check                                         # unit + Kafka integration tests (Docker)
```

`ExchangeEngineLegTest` pins the MKT-only rule, `ExchangeEngineReplaceTest` the replace protocol, and
`FixedFillPlannerTest` and `RandomFillPlannerTest` the two fill models.

In compose, set `SIMULATOR_FILL_MODEL=fixed` from the shell before a load run, and choose the number of
fills with `SIMULATOR_FILL_SLICES`. See
[Mission Control and Developer Tools](../tools/mission-control-and-dev-tools.md).
