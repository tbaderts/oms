---
type: service
title: Exchange Simulator
description: oms-exchange-simulator plays a FIX-style trading venue for development and demos. It reads OMS orders from Kafka, prices them against reference prices from the price service, and answers with accept, fill, reject, cancel and cancel-reject commands on the commands topic. Covers its rules, configuration and failure behaviour.
tags: [exchange-simulator, venue, kafka, fix, market-data, testing]
verified:
  - by: openwiki/0.5.1
    at: 2026-11-28T15:24:01.330Z
sources:
  - id: openwiki-source-54c14dd8084d641f0557db65
    resource: repo://oms-exchange-simulator/README.md
  - id: openwiki-source-dee0ae916468fa8f3abb6614
    resource: repo://oms-exchange-simulator/src/main/java/org/example/simulator/engine/ExchangeEngine.java
  - id: openwiki-source-8a831beadffb18612b6b31ac
    resource: repo://oms-exchange-simulator/src/main/java/org/example/simulator/engine/FillSlicer.java
  - id: openwiki-source-0eed9710ba972e6bb1f6abd6
    resource: repo://oms-exchange-simulator/src/main/java/org/example/simulator/engine/LimitPriceRules.java
  - id: openwiki-source-c15a9fdc4cf2483563008eeb
    resource: repo://oms-exchange-simulator/src/main/java/org/example/simulator/engine/OrderEvaluator.java
  - id: openwiki-source-fc999a98d88f3179f8f963f4
    resource: repo://oms-exchange-simulator/src/main/java/org/example/simulator/kafka/CommandGateway.java
  - id: openwiki-source-265f5843b096de1e5e6bdc6f
    resource: repo://oms-exchange-simulator/src/main/java/org/example/simulator/kafka/CommandHeaders.java
  - id: openwiki-source-cc62e32222c84e2ec41b7fdf
    resource: repo://oms-exchange-simulator/src/main/java/org/example/simulator/marketdata/ReferencePriceService.java
  - id: openwiki-source-cde645e1b3ca03e65aab196c
    resource: repo://oms-exchange-simulator/src/main/resources/application.yml
generated: { by: "claude-code", at: "2026-11-28T15:24:01.330Z" }
---

# Exchange Simulator

`oms-exchange-simulator` (port **8094**) is a simulated US equity venue. It talks to oms-core **only
through Kafka** and the shared contracts:

- It reads `OrderMessage` from `oms_orders`.
- It answers with bare command records on `commands`.

oms-core must run with `KAFKA_ENABLED=true` for the loop to work. The command processing on the oms-core
side is described in [Order Lifecycle and Execution Processing](../oms-core/order-and-execution-flows.md).

| Venue event (FIX) | Command sent to oms-core |
|---|---|
| ExecutionReport ExecType=0 New | `OrderAcceptCmd` |
| ExecutionReport ExecType=F Trade | `ExecutionCreateCmd` (`execType=F`, `lastMkt` = `simulator.last-mkt`, default `XSIM`) |
| ExecutionReport ExecType=8 Rejected | `OrderRejectCmd` with a reason |
| ExecutionReport ExecType=4 Canceled | `OrderCancelCmd` |
| OrderCancelReject (35=9) | `OrderCancelRejectCmd` |

## What triggers it

`OrderMessageListener` decodes each record (raw bytes through `OrderMessageDecoder`, so a dead letter
keeps the original bytes) and enqueues it on `ExchangeEngine`. The engine runs on **one thread**,
like a real matching engine, so each order's events are handled strictly in sequence. It reacts to
only two things:

1. **The first sight of an order in state UNACK.** This is treated as a NewOrderSingle. The order is
   evaluated and then rejected, or acknowledged and then filled, rested, or cancelled if it is IOC.
2. **A change of the order's cancel state to PCXL.** This is treated as an OrderCancelRequest. Open
   quantity is cancelled. Otherwise the request is refused with a cancel reject. A cancel request for
   an order the engine does not know is refused as `Unknown order`.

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
- Marketable quantity **fills at the reference price**, which gives price improvement for limits.
- **Tick size (Reg NMS Rule 612).** A limit of 1.00 or more must be in whole cents. Below 1.00, steps
  of 0.0001 are allowed. Off-tick prices are rejected.
- **Price collar** (after NYSE Limit Order Price Protection). A buy more than the tier's percentage
  above the reference, or a sell that far below, is rejected. The default tiers are 10 % up to a
  25.00 reference, 5 % up to 50.00, and 3 % above. The passive side is not collared: such an order
  just rests until it is cancelled.
- A non-marketable **IOC** order is cancelled immediately ("IOC order not marketable").

The tick and collar rules are pure functions in `LimitPriceRules`.

**Fills.** `FillSlicer` splits the quantity into `simulator.fill-slices` executions. The first slices
get `floor(qty/n)` whole units and the last takes the remainder, so 100 in three slices is 33, 33, 34.
There is never a zero slice. Quantities are given scale 8. Slices after the first are spaced by
`simulator.fill-delay`. A fill scheduled for an order that was cancelled in the meantime is not sent.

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
- **commandId:** set only on rejects, cancels and cancel rejects, as `<orderId>-<kind>-<eventId>`.
  It is stable across replays and simulator restarts, so oms-core's duplicate detection catches
  re-sends. Accepts and fills carry **no** commandId. oms-core still makes them idempotent: an accept
  is only valid from UNACK, and a fill is unique on `(orderId, execId)`.

Records are **keyed by orderId**, so one order's commands share a partition and the ack always
precedes the fills. The producer is idempotent with `acks=all`. Sends are asynchronous and never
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
acks, executions, rejects, cancels and cancel rejects. These show up as `simulator_*_total`.
Reference-price lookups are counted by source and outcome.

## Running

```bash
cd oms-exchange-simulator
KAFKA_AUTO_REGISTER_SCHEMAS=true ./gradlew bootRun      # standalone against localhost Kafka
./gradlew bootJar && (cd .. && docker compose up -d --build exchange-simulator)
./gradlew check                                         # unit + Kafka integration tests (Docker)
```

In compose, `SIMULATOR_FILL_SLICES` and `SIMULATOR_FILL_DELAY` can be set from the shell to make
fills more realistic for demos and load runs. See
[Mission Control and Developer Tools](../tools/mission-control-and-dev-tools.md).
