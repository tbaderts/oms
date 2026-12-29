---
type: Capability
title: "Order Rejection"
description: "The venue refuses an order, and the OMS records that and why, so a trader sees the reject reason."
tags: [reject, reject-reason, order-lifecycle, notices]
status: stable
updated: "2026-12-28T23:02:14Z"
maturity: "implemented"
commands: ["OrderRejectCmd"]
features: ["openapi:/execute"]
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/OrderLifecycleCommandProcessor.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/LifecycleAction.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/tasks/ValidateLifecycleActionTask.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/lifecycle/OrderLifecycleCommandProcessorTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ExchangeWorkflowIntegrationTest.java"
---
# Order Rejection

When a venue refuses an order, the OMS moves it to REJ, closes its open quantity and keeps the reason.

## How a venue reject is applied

- `OrderRejectCmd` is accepted in UNACK and LIVE. The event is `REJ`; no execution is created.
- The reason is stored as `rejectReason` and as a notice of type `VENUE_REJECT`. Both are published and
  shown in the UI. The text the client sent stays as it is.
- **A market order of a client order:** the client order stays LIVE, and the rejected quantity can be placed
  again.

An order that the OMS itself refuses, for example for a wrong field, never becomes an order: see
[Order Capture](order-capture.md).

## Actors and use cases of order rejection

- [UC-004 Reject an order at the venue](use-cases/UC-004-reject-order.md): [Trader](actors/trader.md), [Venue](actors/venue.md)

## Requirements of order rejection

- [FR-011 Apply market rejects](functional-requirements/FR-011-reject-orders.md)
- [FR-012 Expose the reject reason](functional-requirements/FR-012-expose-reject-reason.md)
- [NFR-001 Idempotent command handling](non-functional-requirements/NFR-001-idempotent-command-handling.md)

## Interfaces and details of order rejection

- [Command API](../domain/interfaces/command-api.md)
- [Message API](../domain/interfaces/message-api.md)
- [Order Lifecycle](../domain/concepts/order-lifecycle.md): states and transitions
- [Notices of an order](../domain/model/order.md#notices-spec-0094)

## Known gaps of order rejection

None known.
