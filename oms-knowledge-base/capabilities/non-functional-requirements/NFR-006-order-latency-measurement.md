---
aliases: [non-functional-requirements/NFR-006-order-latency-measurement]
type: Requirement
title: "Order latency is measured"
description: "Time to acknowledge, OMS processing time and market round trip are measured for every order."
tags: [non-functional, performance]
status: draft
updated: "2026-12-17T22:00:00Z"
id: "NFR-006"
priority: "should"
implementation: "partial"
capability: "/capabilities/order-sla-monitoring.md"
category: "performance"
metric: "Timers oms.order.time_to_ack, oms.order.oms_processing_time, oms.order.market_round_trip, oms.order.time_to_market"
target: "Measured for every order; numeric targets not yet agreed (provisional alert limits: p99 time_to_ack 1 s, p99 oms_processing_time 250 ms, over 5 min)"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/sla/OrderSlaRecorder.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/service/sla/OrderSlaRecorderTest.java"
  - resource: "repo:oms-core/grafana/provisioning/alerting/oms-rules.yml"
---
# Order latency is measured

| Category | Metric | Target |
|---|---|---|
| performance | Timers oms.order.time_to_ack, oms.order.oms_processing_time, oms.order.market_round_trip, oms.order.time_to_market | Measured for every order; numeric targets not yet agreed (provisional alert limits: p99 time_to_ack 1 s, p99 oms_processing_time 250 ms, over 5 min) |

Partial: measurement is built ([FR-030](../functional-requirements/FR-030-measure-order-latency.md)), and an alert
rule watches it (SPEC-0100): `oms-sla-latency` fires when p99 `time_to_ack` is above 1 s or p99
`oms_processing_time` is above 250 ms over 5 minutes, with at least one order in the window. Those
limits are **provisional**; agreed numeric targets are still open, and agreeing them is a product
decision. Alert details: [Observability](../../infrastructure/observability.md#alerts).

The intervals (SPEC-0139): `time_to_ack` is receipt to the create's commit, and
`oms_processing_time` is receipt to the broker's acknowledgement of the order's creation, so it
includes the time in the outbox. Only committed changes are measured. Definitions:
[Order SLA Monitoring](../order-sla-monitoring.md#behaviour).

Capability: [order-sla-monitoring](../order-sla-monitoring.md).
