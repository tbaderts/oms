---
aliases: [functional-requirements/FR-030-measure-order-latency]
type: Requirement
title: "Measure order latency at SLA checkpoints"
description: "The OMS stamps received, ack, market-send and market-ack checkpoints on each order once and records time-to-ack, processing, market round-trip and time-to-market timers."
tags: [functional, order-sla-monitoring, latency, sla, timers]
status: stable
updated: "2026-12-28T23:17:51Z"
id: "FR-030"
priority: "should"
implementation: "implemented"
capability: "/capabilities/order-sla-monitoring.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/sla/OrderSlaRecorder.java"
  - resource: "repo:oms-core/src/main/resources/db/changelog/004-sla-timestamps.yaml"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/sla/OrderSlaRecorderTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/SlaTimerIntegrationTest.java"
---
# Measure order latency at SLA checkpoints

Metrics `oms.order.time_to_ack`, `oms.order.oms_processing_time`, `oms.order.market_round_trip`,
`oms.order.time_to_market`, tagged with `leg` and `venue` (a configured venue, `OTHER` or the default
venue). Each checkpoint is stamped once; negative durations are dropped; a missing start checkpoint
records no latency.

A timer is recorded only after the transaction that stamped it commits.
`time_to_ack` runs from receipt to the create's commit; `oms_processing_time` runs from receipt to
the broker's acknowledgement of the order's creation, recorded by the outbox relay. The definitions
are in [Order SLA Monitoring](../order-sla-monitoring.md#behaviour).

Capability: [order-sla-monitoring](../order-sla-monitoring.md).
