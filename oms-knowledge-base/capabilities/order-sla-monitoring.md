---
type: Capability
title: "Order SLA Monitoring"
description: "Measuring the latency of orders: how long the OMS takes to accept an order, publish it, and get the answer of the venue."
tags: [sla, latency, performance, response-time, time-to-market, metrics]
status: stable
updated: "2026-12-28T23:09:41Z"
maturity: "implemented"
commands: []
features: []
generated: { by: claude-code/claude-opus-5-5, at: "2026-11-02T16:40:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/sla/OrderSlaRecorder.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OutboxRelay.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/calendar/VenueResolver.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/sla/OrderSlaRecorderTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/SlaTimerIntegrationTest.java"
---
# Order SLA Monitoring

The OMS measures for every order how long each part of its way to the market takes.

## Behaviour

The order stores when it was received, when it was acknowledged to the sender, when it was handed over for the
market, and when the venue accepted it. Four timers come from them:

| Timer | From | To |
|---|---|---|
| `oms.order.time_to_ack` | the order is received | its create is committed |
| `oms.order.oms_processing_time` | the order is received | the broker has acknowledged the message that publishes the new order |
| `oms.order.market_round_trip` | the create stamps the hand-over, before its commit, so the time in the outbox counts | the venue's accept arrives at the OMS |
| `oms.order.time_to_market` | the order is received | the venue's accept arrives at the OMS |

- **Only what happened counts.** A timer is recorded after the commit, so a refused order measures nothing.
- **Tags.** `leg` separates client and market orders. `venue` is a venue with a trading calendar, the default
  venue when none is named, or `OTHER`.
- **A client order** has only `time_to_ack`, since no venue gets it.

## Where the latency is watched

The timers are on the Grafana dashboards, and an alert watches the latency; see
[Observability](../infrastructure/observability.md#dashboards) and
[System Monitoring and Alerting](monitoring-and-alerting.md).

## Actors and use cases of Order SLA Monitoring

- [UC-013 Monitor order latency and processing](use-cases/UC-013-monitor-latency.md): [Operations User](actors/operations-user.md)

## Requirements of Order SLA Monitoring

- [FR-030 Measure order latency at SLA checkpoints](functional-requirements/FR-030-measure-order-latency.md)
- [NFR-006 Order latency is measured](non-functional-requirements/NFR-006-order-latency-measurement.md)

## Interfaces and details of Order SLA Monitoring

- [Order](../domain/model/order.md): the stored times
- [Observability](../infrastructure/observability.md): metrics, alerts and runbooks
- [Performance Measurements](../architecture/performance-measurements.md): measured figures

## Known gaps of Order SLA Monitoring

- **No latency target is agreed.** The limits of the alert are provisional.
