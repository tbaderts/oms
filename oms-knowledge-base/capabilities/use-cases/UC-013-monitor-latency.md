---
type: Use Case
title: "Monitor order latency and processing"
description: "Operations watches how long orders take from receipt to the market."
tags: [use-case, latency, sla, performance]
status: stable
updated: "2026-12-28T23:09:41Z"
id: "UC-013"
actors: [/capabilities/actors/operations-user.md]
capability: "/capabilities/order-sla-monitoring.md"
---
# UC-013 Monitor order latency and processing

Operations watches how long orders take from receipt to the market.

Capability: [order-sla-monitoring](../order-sla-monitoring.md). Actors: [Operations User](../actors/operations-user.md).

## Preconditions

- Metrics export is on.

## Main Flow

1. The OMS stamps checkpoints on every order and records the time between them.
2. Operations watches the p99 of these times on the OMS Overview dashboard.

## Alternative Flows

- The p99 of `time_to_ack` or `oms_processing_time` over the last 5 minutes is above its limit: the alert `oms-sla-latency` fires.
- Metrics export is off, as in a host-native run: nothing is shown.

## Postconditions

- Operations knows how fast orders are processed.

## Requirements

- [FR-030 Measure order latency at SLA checkpoints](../functional-requirements/FR-030-measure-order-latency.md)
- [NFR-006 Order latency is measured](../non-functional-requirements/NFR-006-order-latency-measurement.md)
