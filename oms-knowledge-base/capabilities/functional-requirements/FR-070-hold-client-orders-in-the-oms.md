---
type: Requirement
title: "Hold client orders in the OMS"
description: "A client order (leg CLI) is accepted by the OMS itself and stays there; the venue never works it."
tags: [functional, client-order, order-tree, care-order]
status: stable
updated: "2026-12-28T23:20:29Z"
id: "FR-070"
priority: "must"
implementation: "implemented"
capability: "/capabilities/client-order-working.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/command/tasks/SetOrderStateTask.java"
  - resource: "repo:oms-exchange-simulator/src/main/java/org/omslab/simulator/engine/ExchangeEngine.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ClientOrderIntegrationTest.java"
  - resource: "repo:oms-exchange-simulator/src/test/java/org/omslab/simulator/engine/ExchangeEngineLegTest.java"
---
# Hold client orders in the OMS

A client order (leg CLI) is accepted by the OMS itself and stays there; the venue never works it.

- **Given** a new order with `leg` CLI,
- **when** it is created,
- **then** its state is LIVE at once, with nothing placed, and the simulated venue does not answer it.

An order created without a leg is a market order and waits for the venue in UNACK.

**Gap:** a create may name a parent order that does not exist or is not a client order. Only a create under an existing client order is refused, whatever its own leg.

Capability: [client-order-working](../client-order-working.md).
