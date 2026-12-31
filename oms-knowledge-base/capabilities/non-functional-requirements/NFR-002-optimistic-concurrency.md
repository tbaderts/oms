---
aliases: [non-functional-requirements/NFR-002-optimistic-concurrency]
type: Requirement
title: "Concurrency on orders"
description: "Concurrent commands on one order or order tree never overwrite each other: they wait for the row lock, and a command that loses is retried or answered 409."
tags: [non-functional, consistency, locking, concurrency]
status: stable
updated: "2026-12-31T08:37:48Z"
id: "NFR-002"
priority: "must"
implementation: "implemented"
capability: "/capabilities/order-cancellation.md"
category: "consistency"
metric: "Lost updates under concurrent commands on one order"
target: "0; over REST a command that loses is answered 409, retryable"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/tree/TreeLock.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OrderEventAppender.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/api/GlobalExceptionHandler.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderVersionIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderTreeConcurrencyIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/LockTimeoutIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/CommandErrorPolicyIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/api/CommandControllerWebMvcTest.java"
---
# NFR-002 Concurrency on orders

Concurrent commands on one order or order tree never overwrite each other: they wait for the row lock, and a command that loses is retried or answered 409.

| Category | Metric | Target |
|---|---|---|
| consistency | Lost updates under concurrent commands on one order | 0; over REST a command that loses is answered 409, retryable |

## How it is met

- **Row locks first.** `TreeLock` locks the root of the order tree and then the order, so commands on one tree
  run one after the other.
- **Version check as the safety net.** `OrderEventAppender` writes the event with the order's `version` plus 1. The unique key
  `(order_id, version)` lets only one of two writers commit; the other gets an optimistic locking failure.
- **The loser is not refused.** A lock timeout, a deadlock and a version conflict are all Spring
  `ConcurrencyFailureException`s. Over Kafka the command is retried without end and never dead-lettered. Over REST the
  answer is 409 `concurrent-modification` with `retryable: true`.

Lock order and limits: [Transactions and Locking](../../architecture/patterns/transaction-handling.md).

## How it is verified

- `OrderVersionIntegrationTest`: of two writers that read the same version one commits, and a second fill waits for
  the first and applies on top.
- `OrderTreeConcurrencyIntegrationTest`: two placements cannot both take the last quantity, and concurrent fills of
  two market orders add up on the client order.
- `LockTimeoutIntegrationTest` and `CommandControllerWebMvcTest`: the 409 over REST.
- `CommandErrorPolicyIntegrationTest`: a conflict that outlasts the retry window is not dead-lettered.

Capability: [Order Cancellation](../order-cancellation.md).
