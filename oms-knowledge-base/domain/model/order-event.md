---
aliases: [domain/order-event]
type: Domain Concept
title: "Order Event"
description: "The fields of an order_events row: version, event type, command, resulting state, order snapshot, changed fields, principal, correlation and tree links, with the list of all 25 event types."
tags: [event-sourcing, order-events, audit, entity, event-types]
status: stable
updated: "2026-12-31T08:37:48Z"
entity: "OrderEvent"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/model/OrderEvent.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/model/Event.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OrderEventAppender.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OrderReplayService.java"
  - resource: "repo:oms-core/src/main/resources/db/changelog/003-event-sourcing-and-outbox.yaml"
  - resource: "repo:oms-core/src/main/resources/db/changelog/006-order-event-command-id.yaml"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/EventSourcingIntegrationTest.java"
relations:
  specifies: [/capabilities/event-sourcing-and-replay.md]
  decidedBy: [ADR-002]
---
# Order Event

An order event is one row of `order_events`: one change of one order, with the command that caused it and the
order after it. This page describes the fields. How the table works is on
[Event Log](../../framework/event-log.md).

## Fields

The entity is `OrderEvent`. The query API returns nearly the same fields as `OrderEventDto`.

| Field | Meaning |
|---|---|
| `id` | The database id, `eventId` in the messages and the query API. Unique over all orders, rising within an order tree |
| `orderId`, `version` | The order, and its sequence of changes from 1 without gaps. The order's `version` is that of its latest event |
| `event` | What happened, see [below](#event-types) |
| `command` | The command that caused the change, as JSON |
| `commandId` | The command's id; unique per order. Empty for a create sent without one and for the event that settles a client order's pending request |
| `execId` | The execution, for a fill, bust, whack or correction. A correction names the corrected execution, not the new one. Empty on the event a client order gets from it |
| `resultingState` | The order state after the change |
| `orderSnapshot`, `schemaVersion` | The full order after the change as JSON, and the version of that JSON |
| `changes` | The fields that changed, as `{"cumQty": {"from": 0, "to": 40}}`. The first event lists every field that was set |
| `timeStamp` | When it was recorded; decides the partition |
| `correlationId`, `causationId` | The business flow, and the `eventId` of the event that caused the command. Without a correlation id, the root order id is recorded |
| `principal`, `source` | Who sent the command, and where it came in: `REST`, `KAFKA` or `SCHEDULER` |
| `rootOrderId` | The root of the order's tree; the order itself when it is the root |
| `causedByOrderId`, `causedByOrderVersion` | The event of another order in the tree that caused this one |

The principal is the token's user on REST, the producer named in the header on Kafka, and `oms-core:expiry` or
`oms-core:end-of-day` for a job.

## Event types

The enum `Event` has 25 values.

| Group | Events |
|---|---|
| Creation and end | `NEW_ORDER`, `ACK`, `REJ`, `EXP`, `CLOSE` |
| Fills | `PARTIAL_FILL`, `FILL` |
| Cancel | `CXL_REQUEST`, `CXL`, `CXL_REJ` |
| Replace | `REPLACE_REQUEST`, `REPLACE`, `REPLACE_REJ` |
| Execution taken off or corrected | `EXEC_BUST`, `EXEC_WHACK`, `EXEC_CORRECT` |
| On a client order: placement | `PLACE` |
| On a client order: a market order's change | `CHILD_REJ`, `CHILD_CXL`, `CHILD_EXP`, `CHILD_CXL_REJ`, `CHILD_REPLACE`, `CHILD_REPLACE_REJ`, `CHILD_EXEC_BUST`, `CHILD_EXEC_CORRECT` |

A client order also gets `PARTIAL_FILL` and `FILL` for the fills of its market orders. Which state change goes
with which event is on [Order Lifecycle](../concepts/order-lifecycle.md).

## Events in an order tree

One command can append events on several orders in one transaction. `causedByOrderId` and `causedByOrderVersion` link
them.

- **Upward.** A market order's change appends an event on its client order, for example `CHILD_REJ`. An
  acknowledgement, a request and a close do not.
- **Downward.** A client order's cancel appends a `CXL_REQUEST` on each open market order. Its price replace
  appends a `REPLACE_REQUEST` on each open market order whose type carries a price.
- **Resolution.** The answer that settles a client order's pending request appends one more event on it, such as
  `CXL` or `REPLACE`. This one never has a `commandId`, because the event before it usually holds the command's
  id. When a market order's close settles the request, it is the client order's only event of that command.

`rootOrderId` marks the events of one tree, and the database id gives their order. No index covers it. The rules are on
[Order Tree Handling](../concepts/order-tree.md).

## Executions in the log

An [execution](execution.md) belongs to its order and has no log of its own. A fill event creates it, and a
later event of the same order takes it off or corrects it, named in `execId`. A correction also creates the
execution that replaces it; `command` holds its data. So the order's versions answer
questions such as "was this fill busted before the next one came?".

## Older rows

Rows written by earlier builds can lack some fields.

| Empty field | Read it as |
|---|---|
| `schemaVersion` | Version 1; the snapshot is upcast on read |
| `rootOrderId` | The order itself |
| `correlationId`, `causationId`, `principal`, `source`, `changes` | Not recorded |

A `timeStamp` of 1970-01-01 marks an unknown time.

## Related

- [Event Sourcing](../../architecture/concepts/event-sourcing.md), [Event Log](../../framework/event-log.md)
- [Order State](order-state.md), [Outbox Message](outbox-message.md), [Command Log](command-log.md)
- Capability: [Event Sourcing and Replay](../../capabilities/event-sourcing-and-replay.md)
