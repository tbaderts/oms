---
aliases: [functional-requirements/FR-005-acknowledge-orders]
type: Requirement
title: "Move acknowledged orders to LIVE"
description: "An OrderAcceptCmd for an UNACK order moves it to LIVE, records an ACK event, stamps the market-ack time and stages the order for publication."
tags: [functional, order-acceptance, acknowledge, ack]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-005"
priority: "must"
implementation: "implemented"
capability: "/capabilities/order-acceptance.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/OrderLifecycleCommandProcessor.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/lifecycle/OrderLifecycleCommandProcessorTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/CommandListenerKafkaIntegrationTest.java"
---
# Move acknowledged orders to LIVE

On market acknowledgement the order moves UNACK → LIVE (validated by the state machine) and
is saved. The event `ACK` is recorded and the updated order is staged for `oms_orders`.
`marketAckTime` gets the time the command arrived.

Capability: [order-acceptance](../order-acceptance.md).
