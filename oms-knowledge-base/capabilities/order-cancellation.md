---
type: Capability
title: "Order Cancellation"
description: "Pulling a working order from the market: the client asks to cancel, and the venue confirms or refuses."
tags: [cancel, pull-order, pending-cancel, too-late-to-cancel, order-lifecycle]
status: stable
updated: "2026-12-29T00:37:16Z"
maturity: "implemented"
commands: ["OrderCancelRequestCmd", "OrderCancelCmd", "OrderCancelRejectCmd"]
features: ["openapi:/execute"]
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/OrderLifecycleCommandProcessor.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/LifecycleAction.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/tasks/ValidateLifecycleActionTask.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/lifecycle/OrderLifecycleCommandProcessorTest.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/tree/FanOutToChildrenTask.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ExchangeWorkflowIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ClientCancelFanOutIntegrationTest.java"
---
# Order Cancellation

A client can ask to cancel what is still open of a working order. The venue confirms or refuses, and the
order's `cancelState` shows where the request stands.

## How a market order is cancelled

| Step | Command | `cancelState` | State |
|---|---|---|---|
| The client asks | `OrderCancelRequestCmd` | PCXL | LIVE |
| The venue confirms | `OrderCancelCmd` | CXL | CXL, `leavesQty` 0, fills stay |
| The venue refuses | `OrderCancelRejectCmd` | REJ, with a notice | LIVE |

- A request is refused when the order is not LIVE, has nothing open, or already has a cancel pending. A market
  order whose replace is pending can still be cancelled.
- A venue may cancel without being asked.
- Commands for one order wait for each other on its row lock.

## How a client order is cancelled

- **Without an open market order** it is cancelled at once, its unplaced quantity included.
- **With open market orders** each one is asked to cancel. The client order becomes CXL when the last answer
  leaves none open. If one stays open, the client order stays LIVE with its cancel refused, and asking again
  reaches only what is still open.
- While the request is pending, nothing can be placed from the client order.
- What else is refused while a request is pending in the tree is in
  [Order Tree Handling](../domain/concepts/order-tree.md#requests-that-a-tree-refuses).

## Actors and use cases of order cancellation

- [UC-003 Cancel a working order](use-cases/UC-003-cancel-order.md): [Trader](actors/trader.md), [Client System](actors/client-system.md), [Venue](actors/venue.md)

## Requirements of order cancellation

- [FR-007 Accept cancel requests](functional-requirements/FR-007-request-cancel.md)
- [FR-008 Apply market cancels](functional-requirements/FR-008-confirm-cancel.md)
- [FR-009 Apply cancel rejects](functional-requirements/FR-009-reject-cancel-request.md)
- [FR-010 Ignore redelivered commands](functional-requirements/FR-010-deduplicate-lifecycle-commands.md)
- [FR-073 Cancel a client order through its market orders](functional-requirements/FR-073-cancel-a-client-order-through-its-market-orders.md)
- [NFR-001 Idempotent command handling](non-functional-requirements/NFR-001-idempotent-command-handling.md)
- [NFR-002 Concurrency on orders](non-functional-requirements/NFR-002-optimistic-concurrency.md)

## Interfaces and details of order cancellation

- [Command API](../domain/interfaces/command-api.md)
- [Message API](../domain/interfaces/message-api.md)
- [Order Lifecycle](../domain/concepts/order-lifecycle.md): states and transitions
- [Order Tree Handling](../domain/concepts/order-tree.md): the rules between client and market orders
- [Transactions and Locking](../architecture/patterns/transaction-handling.md): row locks and their order

## Known gaps of order cancellation

- **A cancel that follows an unanswered replace** (TD-39): if the venue confirms the replace first, the confirmation is refused
  and holds the order tree.
- The UI has no cancel button; a cancel needs an API client.
