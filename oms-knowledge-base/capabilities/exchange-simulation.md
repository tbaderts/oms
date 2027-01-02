---
type: Capability
title: "Exchange Simulation"
description: "A simulated venue that accepts, fills, rejects, cancels and replaces market orders, so the whole order lifecycle runs without a real market."
tags: [exchange-simulator, simulated-venue, test-market, fills, tick-size, price-collar]
status: stable
updated: "2027-01-02T08:11:41Z"
maturity: "implemented"
commands: []
features: []
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-exchange-simulator/src/main/java/org/omslab/simulator/engine/ExchangeEngine.java"
  - resource: "repo:oms-exchange-simulator/src/main/java/org/omslab/simulator/engine/OrderEvaluator.java"
  - resource: "repo:oms-exchange-simulator/src/main/java/org/omslab/simulator/engine/LimitPriceRules.java"
  - resource: "repo:oms-exchange-simulator/src/main/java/org/omslab/simulator/engine/RandomFillPlanner.java"
  - resource: "repo:oms-exchange-simulator/src/main/java/org/omslab/simulator/marketdata/ReferencePriceService.java"
  - resource: "repo:oms-exchange-simulator/src/test/java/org/omslab/simulator/engine/ExchangeEngineTest.java"
  - resource: "repo:oms-exchange-simulator/src/test/java/org/omslab/simulator/engine/OrderEvaluatorTest.java"
  - resource: "repo:oms-exchange-simulator/src/test/java/org/omslab/simulator/kafka/ExchangeSimulatorKafkaIntegrationTest.java"
relations:
  dependsOn: [/architecture/context/exchange-simulator.md, /capabilities/event-publication.md]
---
# Exchange Simulation

The OMS has no connection to a real market. The exchange simulator plays the venue: it reads the market orders
from `oms_orders` and answers with commands, as a venue adapter would.

## What the simulated venue does with an order

| Order | Answer |
|---|---|
| MARKET | accepted and filled at the reference price |
| LIMIT that reaches the reference price | accepted and filled |
| LIMIT that does not | accepted and left open; cancelled if IMMEDIATE_OR_CANCEL |
| Unknown symbol, other order type | rejected |
| Limit off the tick size (0.01, or 0.0001 below 1), or too far through the reference price (3 to 10 %) | rejected |
| Cancel request | the open rest is cancelled, or the request is refused |
| Replace request | confirmed or refused |

- **The reference price** comes from the [price service](../architecture/context/price-service.md).
- **Client orders** are ignored; they never go to a venue.
- **A replay is harmless.** The command ids are derived from the order event, so the OMS recognises a repeat.

## How the simulated venue fills

- **`fixed`:** the same input gives the same fills, for tests.
- **`random`:** a random number of fills around the reference price, at random intervals. This is the default
  of the compose stack.

## How a test decides the venue's answer

A test can tell the venue how to answer one order: reject it with a given reason, fill only part of it, cancel the rest,
or answer late. It can also make the venue misbehave: repeat or lose an answer, send the fill before the accept, report more than
the order, bust or correct the fill. All other orders are answered as above. The API for this is off by default.

## Actors and use cases of exchange simulation

- [UC-012 Run the order lifecycle against a simulated venue](use-cases/UC-012-simulate-venue.md): [Venue](actors/venue.md), [Developer](actors/developer.md)

## Requirements of exchange simulation

- [FR-027 Decide the venue outcome of an order](functional-requirements/FR-027-decide-venue-outcome.md)
- [FR-098 Refuse prices an exchange would refuse](functional-requirements/FR-098-refuse-prices-an-exchange-would-refuse.md)
- [FR-099 Fill at the price service's price](functional-requirements/FR-099-fill-at-the-price-services-price.md)
- [FR-028 Split executions into several fills](functional-requirements/FR-028-slice-fills.md)
- [FR-058 Fill orders the way an exchange does](functional-requirements/FR-058-simulate-exchange-like-fills.md)
- [FR-029 Drive the OMS lifecycle over Kafka](functional-requirements/FR-029-drive-oms-lifecycle.md)
- [FR-100 Answer cancel and replace requests](functional-requirements/FR-100-answer-cancel-and-replace-requests.md)
- [FR-103 Instruct the venue for one order](functional-requirements/FR-103-instruct-the-venue.md)

## Interfaces and details of exchange simulation

- [Exchange Simulator](../architecture/context/exchange-simulator.md): triggers, settings and limits
- [Message API](../domain/interfaces/message-api.md)

## Known gaps of exchange simulation

- It fills only MARKET and LIMIT orders, not stop orders.
- It busts or corrects a trade only when a test tells it to.
- FILL_OR_KILL has no rule of its own.
