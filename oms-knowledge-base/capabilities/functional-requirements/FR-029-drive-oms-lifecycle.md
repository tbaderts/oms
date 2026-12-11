---
aliases: [functional-requirements/FR-029-drive-oms-lifecycle]
type: Requirement
title: "Drive the OMS lifecycle over Kafka"
description: "For each new UNACK order on oms_orders the simulator sends ack, fills, reject or cancel commands to the commands topic, and answers cancel and replace requests."
tags: [functional, exchange-simulation]
status: draft
updated: "2026-12-11T12:00:00Z"
id: "FR-029"
priority: "must"
implementation: "implemented"
capability: "/capabilities/exchange-simulation.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-exchange-simulator/src/main/java/org/example/simulator/kafka/OrderMessageListener.java"
  - resource: "repo:oms-exchange-simulator/src/main/java/org/example/simulator/kafka/CommandGateway.java"
  - resource: "repo:oms-exchange-simulator/src/main/java/org/example/simulator/engine/ExchangeEngine.java"
  - resource: "repo:oms-exchange-simulator/src/test/java/org/example/simulator/kafka/ExchangeSimulatorKafkaIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/ExchangeWorkflowIntegrationTest.java"
---
# Drive the OMS lifecycle over Kafka

A pending cancel (PCXL) on a resting order produces a cancel. A pending replace (PMOD) on an open
order produces a replace (`OrderReplaceCmd`) when its pending quantity is at least what is filled,
else a cancel reject (SPEC-0023). Single-threaded engine, so each order's events are handled in sequence.

Capability: [exchange-simulation](../exchange-simulation.md).
