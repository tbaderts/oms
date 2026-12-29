---
type: Capability
title: "Order Acceptance"
description: "The venue acknowledges an order, and the OMS marks it as working (LIVE), so it can be filled, replaced or cancelled."
tags: [order-acceptance, acknowledge, ack, order-lifecycle]
status: stable
updated: "2026-12-28T23:02:14Z"
maturity: "implemented"
commands: ["OrderAcceptCmd"]
features: ["openapi:/execute"]
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/OrderLifecycleCommandProcessor.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/LifecycleAction.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/tasks/ValidateLifecycleActionTask.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/lifecycle/OrderLifecycleCommandProcessorTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/CommandListenerKafkaIntegrationTest.java"
---
# Order Acceptance

A market order waits in state UNACK until the venue acknowledges it with `OrderAcceptCmd`. Then it is LIVE.

## How an acknowledgement is applied

- The order moves from UNACK to LIVE, and `marketAckTime` gets the time the answer arrived. The event is
  `ACK`, and the order is published.
- **A repeat** with the same `commandId` is refused as a duplicate: `409` over REST, acknowledged on Kafka.
- **Any other acknowledgement** of an order that is not UNACK is refused.
- **A client order** needs no acknowledgement: the OMS accepts it itself.

## Actors and use cases of order acceptance

- [UC-002 Acknowledge an order at the venue](use-cases/UC-002-acknowledge-order.md): [Venue](actors/venue.md)

## Requirements of order acceptance

- [FR-005 Move acknowledged orders to LIVE](functional-requirements/FR-005-acknowledge-orders.md)
- [FR-006 Refuse invalid acknowledgements](functional-requirements/FR-006-refuse-invalid-acceptance.md)

## Interfaces and details of order acceptance

- [Command API](../domain/interfaces/command-api.md)
- [Message API](../domain/interfaces/message-api.md)
- [Order Lifecycle](../domain/concepts/order-lifecycle.md): states and transitions
- [State Machine Framework](../framework/state-machine.md)
- [Order State](../domain/model/order-state.md)

## Known gaps of order acceptance

None known.
