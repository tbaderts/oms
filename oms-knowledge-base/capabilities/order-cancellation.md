---
type: Capability
title: "Order Cancellation"
description: "Client cancel requests and the market's cancel confirmations and refusals."
tags: [cancel, order-lifecycle, orders]
status: draft
updated: "2026-12-11T12:00:00Z"
maturity: "implemented"
commands: ["OrderCancelRequestCmd", "OrderCancelCmd", "OrderCancelRejectCmd"]
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/lifecycle/OrderLifecycleCommandProcessor.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/lifecycle/LifecycleAction.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/lifecycle/tasks/ValidateLifecycleActionTask.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/lifecycle/tasks/ApplyLifecycleActionTask.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/lifecycle/tasks/DeduplicateCommandTask.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/tree/FanOutToChildrenTask.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/tree/PendingRequestResolver.java"
---
# Order Cancellation

## Summary

A client can ask to cancel the open quantity of a working order; the market confirms
(cancel) or refuses (cancel reject). The OMS tracks this in `cancelState`.

## Actors

Clients (cancel request); the market (cancel, cancel reject).

## Behaviour

`OrderLifecycleCommandProcessor` handles all four lifecycle commands with one pipeline:
`LoadOrderTask` → `DeduplicateCommandTask` → `CheckExpectedVersionTask` → `ValidateLifecycleActionTask` →
`ApplyLifecycleActionTask` → `SaveOrderTask` → `PublishOrderEventTask` (records the event and stages
publication) → `FanOutToChildrenTask` → `RippleToParentTask` (order trees). `LifecycleAction` is the rule table (target state,
cancel state, event, whether open quantity closes, effect on `rejectReason`). Concurrent updates fail
with an optimistic-lock conflict (409).

**A client order with open market orders (SPEC-0023).** The cancel request fans out in one
transaction: the client and each open market order (NEW, UNACK or LIVE with something open) go PCXL,
and each market order's `CXL_REQUEST` names the client's event as its cause. Each venue answer is
recorded on the client (`CHILD_CXL`, `CHILD_CXL_REJ`); a market order filled in full counts as
answered. The answer that leaves none pending resolves the client:

- **Nothing left open:** the client is CXL with `leavesQty` 0, its unplaced quantity included; its
  fills stay.
- **A market order still open** (its cancel was refused): the client stays LIVE with cancelState REJ.
  Asking again fans out to the market orders still open only.
- **A bust reopening a market order** that was filled when the cancel fanned out (SPEC-0030): it was
  never asked, so the client resolves as cancel-rejected, "a cancel was refused or a bust reopened
  one". Asking again reaches the reopened order.

One cancel or replace at a time on a client order; a second is refused while one is pending.
While it is pending, no market order can be placed from the client. A cancel that would fan out is
refused while one of the client's open market orders still awaits the venue's answer to a request of
its own. Any later event of the last pending market order resolves the client, an administrative
close included, so a request never stays pending once nothing is left to answer it.
Without an open market order, the cancel applies at once (CXL, no PCXL).

## Use cases

- [UC-003 Cancel a working order](use-cases/UC-003-cancel-order.md)

## Requirements

- [FR-007 Accept cancel requests](functional-requirements/FR-007-request-cancel.md)
- [FR-008 Apply market cancels](functional-requirements/FR-008-confirm-cancel.md)
- [FR-009 Apply cancel rejects](functional-requirements/FR-009-reject-cancel-request.md)
- [FR-010 Ignore redelivered lifecycle commands](functional-requirements/FR-010-deduplicate-lifecycle-commands.md)
- [NFR-001 Idempotent command handling](non-functional-requirements/NFR-001-idempotent-command-handling.md)
- [NFR-002 Optimistic concurrency](non-functional-requirements/NFR-002-optimistic-concurrency.md)

## Interfaces and domain

[Command API](../domain/interfaces/command-api.md), [Kafka Topics](../domain/interfaces/message-api.md); [Order State](../domain/model/order-state.md).

## Detailed specifications

- [Order Lifecycle Management Specification](../domain/concepts/order-lifecycle.md)
- [Replace, Cancel and Reject Operations](../domain/concepts/order-replace.md) (§5: cancel propagation for two-level trees is built)

## Known gaps

- Trees deeper than two levels: the fan-out reaches the client's market orders only.

## Verification

`OrderLifecycleCommandProcessorTest`, `ExchangeWorkflowIntegrationTest`, `CommandControllerWebMvcTest`,
`ClientCancelFanOutIntegrationTest`, `TreeRequestConcurrencyIntegrationTest`. Conventions: [Testing Patterns](../delivery/testing.md).
