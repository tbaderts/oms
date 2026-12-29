---
type: Concept Paper
title: "Market Adapter (planned)"
description: "The planned venue adapter that will connect the OMS to real markets over FIX, taking the exchange simulator's place behind the same Kafka contract: consume oms_orders, answer with commands."
tags: [market-adapter, venue, fix, connectivity, planned]
status: draft
updated: "2026-12-28T22:49:00Z"
sources:
  - resource: "repo:oms-exchange-simulator/src/main/java/org/omslab/simulator/kafka/CommandGateway.java"
---
# Market Adapter (planned)

> **Status: planned, nothing built.** The OMS has no market connectivity. The
> [exchange simulator](exchange-simulator.md) plays the venue so the whole lifecycle can run.

## Role of the market adapter

The market adapter will be a separate service between the OMS and real venues. The capability it
serves is [Market Connectivity](../../capabilities/market-connectivity.md).

- **In:** it consumes `oms_orders` and acts on market orders (new order, cancel, replace),
  translating them to FIX (`NewOrderSingle`, `OrderCancelRequest`, `OrderCancelReplaceRequest`) for the venue.
- **Out:** it turns the venue's execution reports into OMS commands on the `commands` topic
  (`OrderAcceptCmd`, `OrderRejectCmd`, `ExecutionCreateCmd`, `OrderCancelCmd`,
  `OrderReplaceCmd`, `OrderCancelRejectCmd`), each with a `CommandHeader`, exactly as the simulator does today
  ([Message API](../../domain/interfaces/message-api.md)).
- It owns the FIX sessions (logon, sequence numbers, resend, heartbeats) and nothing about order
  state: the OMS stays the system of record.

Because it uses the same contract as the simulator, switching from simulator to venue is a
deployment choice, not an OMS change.

## What is already in place

- Market orders carry `leg` MKT, so the adapter can tell them from client orders, which never leave
  the OMS ([Order Tree](../../domain/concepts/order-tree.md)).
- Cancel and replace requests are published as `cancelState` PCXL and PMOD, with the pending values;
  the venue answers with `OrderCancelCmd`, `OrderReplaceCmd` or `OrderCancelRejectCmd`.
- Repeated answers are recognised by their `commandId` ([Idempotence](../concepts/idempotence.md)).

## Open questions

- FIX engine (QuickFIX/J or a commercial engine), and which venues first.
- Expiry: the OMS expires an order by itself and does not cancel it at the venue. That must change
  before a real venue is connected ([TD-28](../technical-debt/technical-debt-register.md#open-debt)).
- Authentication on the `commands` topic
  ([TD-15](../technical-debt/technical-debt-register.md#open-debt)).
