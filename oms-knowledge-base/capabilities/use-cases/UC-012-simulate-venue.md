---
type: Use Case
title: "Run the order lifecycle against a simulated venue"
description: "A developer runs orders end to end without a real market, with the simulator as the venue."
tags: [use-case, simulator, end-to-end, test]
status: stable
updated: "2027-01-01T11:32:01Z"
id: "UC-012"
actors: [/capabilities/actors/developer.md, /capabilities/actors/venue.md]
capability: "/capabilities/exchange-simulation.md"
---
# UC-012 Run the order lifecycle against a simulated venue

A developer runs orders end to end without a real market, with the simulator as the venue.

Capability: [exchange-simulation](../exchange-simulation.md). Actors: [Developer](../actors/developer.md), [Venue](../actors/venue.md).

## Preconditions

- The stack runs with the exchange simulator.

## Main Flow

1. The simulator reads each new market order from `oms_orders`.
2. It decides the outcome from the order type, the time in force, the limit and the reference price of the symbol.
3. It answers with commands: an accept and fills, a reject, or a cancel. Fills are equal slices, or random ones as at a real exchange.
4. It answers later cancel and replace requests.

## Alternative Flows

- The symbol is unknown, or the limit is off the tick size or outside the collar: the order is rejected.
- The price service cannot be reached: static prices are used.
- The simulator is switched off: orders stay UNACK.

## Postconditions

- The order has gone through its lifecycle.

## Requirements

- [FR-027 Decide the venue outcome of an order](../functional-requirements/FR-027-decide-venue-outcome.md)
- [FR-028 Split executions into several fills](../functional-requirements/FR-028-slice-fills.md)
- [FR-058 Fill orders the way an exchange does](../functional-requirements/FR-058-simulate-exchange-like-fills.md)
- [FR-029 Drive the OMS lifecycle over Kafka](../functional-requirements/FR-029-drive-oms-lifecycle.md)
- [FR-098 Refuse prices an exchange would refuse](../functional-requirements/FR-098-refuse-prices-an-exchange-would-refuse.md)
- [FR-099 Fill at the price service's price](../functional-requirements/FR-099-fill-at-the-price-services-price.md)
- [FR-100 Answer cancel and replace requests](../functional-requirements/FR-100-answer-cancel-and-replace-requests.md)
- [FR-103 Instruct the venue for one order](../functional-requirements/FR-103-instruct-the-venue.md)
