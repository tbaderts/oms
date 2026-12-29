---
aliases: [functional-requirements/FR-029-drive-oms-lifecycle]
type: Requirement
title: "Drive the OMS lifecycle over Kafka"
description: "For each new UNACK order on oms_orders the simulator sends ack, fills, reject or cancel commands to the commands topic, and answers cancel and replace requests."
tags: [functional, exchange-simulation, venue, kafka]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-029"
priority: "must"
implementation: "implemented"
capability: "/capabilities/exchange-simulation.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-exchange-simulator/src/main/java/org/omslab/simulator/kafka/OrderMessageListener.java"
  - resource: "repo:oms-exchange-simulator/src/main/java/org/omslab/simulator/kafka/CommandGateway.java"
  - resource: "repo:oms-exchange-simulator/src/main/java/org/omslab/simulator/engine/ExchangeEngine.java"
  - resource: "repo:oms-exchange-simulator/src/test/java/org/omslab/simulator/kafka/ExchangeSimulatorKafkaIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ExchangeWorkflowIntegrationTest.java"
---
# Drive the OMS lifecycle over Kafka

The simulator reads new market orders from `oms_orders` and answers with commands on `commands`, as a
venue would. One thread works the orders, so the events of an order are handled in sequence.

Its answers to cancel and replace requests are [FR-100](FR-100-answer-cancel-and-replace-requests.md).

Capability: [exchange-simulation](../exchange-simulation.md).
