---
aliases: [non-functional-requirements/NFR-006-order-latency-measurement]
type: Requirement
title: "Order latency is measured"
description: "Time to acknowledge, OMS processing time, market round trip and time to market are measured for orders."
tags: [non-functional, performance, latency, sla]
status: stable
updated: "2026-12-28T22:47:40Z"
id: "NFR-006"
priority: "should"
implementation: "implemented"
capability: "/capabilities/order-sla-monitoring.md"
category: "performance"
metric: "Timers oms.order.time_to_ack, oms.order.oms_processing_time, oms.order.market_round_trip, oms.order.time_to_market"
target: "Every committed order is measured. No latency target agreed"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/sla/OrderSlaRecorder.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OutboxRelay.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/sla/OrderSlaRecorderTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/SlaTimerIntegrationTest.java"
  - resource: "repo:oms-core/grafana/provisioning/alerting/oms-rules.yml"
---
# NFR-006 Order latency is measured

Time to acknowledge, OMS processing time, market round trip and time to market are measured for orders.

| Category | Metric | Target |
|---|---|---|
| performance | Timers oms.order.time_to_ack, oms.order.oms_processing_time, oms.order.market_round_trip, oms.order.time_to_market | Every committed order is measured. No latency target agreed |

## How it is met

`OrderSlaRecorder` records the timers after the transaction has committed, so a create that is rolled back is not
measured. They are tagged by `leg` and `venue`. A client order is never sent to a venue, so it has only the time to
acknowledge. Definitions of the intervals: [Order SLA Monitoring](../order-sla-monitoring.md#behaviour), and the
requirement [FR-030](../functional-requirements/FR-030-measure-order-latency.md).

The alert `oms-sla-latency` watches two of them, with provisional limits over 5 minutes: p99 time to acknowledge above
1 s, or p99 processing time above 250 ms ([Observability](../../infrastructure/observability.md#oms-sla-latency)).

## How it is verified

- `OrderSlaRecorderTest`: each interval, nothing before the commit, nothing after a rollback.
- `SlaTimerIntegrationTest`: a slow insert shows in the time to acknowledge, and the time in the outbox shows in the
  processing time.

## Known gaps

- **No target.** Latency targets are a product decision that is still open. The alert limits are placeholders, not targets.

Capability: [Order SLA Monitoring](../order-sla-monitoring.md).
