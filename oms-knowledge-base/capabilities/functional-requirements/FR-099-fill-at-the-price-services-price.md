---
type: Requirement
title: "Fill at the price service's price"
description: "The simulated venue fills at the price service's price, or at a static price when the service cannot answer."
tags: [functional, simulator, reference-price, fills]
status: stable
updated: "2026-12-28T23:11:09Z"
id: "FR-099"
priority: "should"
implementation: "implemented"
capability: "/capabilities/exchange-simulation.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:oms-exchange-simulator/src/main/java/org/omslab/simulator/marketdata/ReferencePriceService.java"
  - resource: "repo:oms-exchange-simulator/src/main/java/org/omslab/simulator/marketdata/PriceServiceQuoteClient.java"
  - resource: "repo:oms-exchange-simulator/src/test/java/org/omslab/simulator/marketdata/ReferencePriceServiceTest.java"
  - resource: "repo:oms-exchange-simulator/src/test/java/org/omslab/simulator/kafka/PriceServiceKafkaIntegrationTest.java"
---
# Fill at the price service's price

The simulated venue fills at the price service's price, or at a static price when the service cannot answer.

- **Given** a symbol the price service quotes,
- **when** the simulator fills a market order for it,
- **then** it uses that price as the reference, or its static price when the service cannot be reached or has no price for the symbol.

The static prices cover five symbols. A symbol without any price is rejected.

Capability: [exchange-simulation](../exchange-simulation.md).
