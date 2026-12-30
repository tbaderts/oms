---
type: Domain Concept
title: "Order-Execution Projection"
description: "One row per execution with its order as of that fill: the fields of order_execution_projection, how fills, busts and corrections change it, and who reads it (GET /api/query/executions, topic oms_order_executions)."
tags: [projection, execution, read-model, entity, booking]
status: stable
updated: "2026-12-28T23:09:57Z"
entity: "OrderExecutionProjectionRow"
generated: { by: claude-code/claude-opus-5-5, at: "2026-11-14T12:00:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/model/OrderExecutionProjectionRow.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/projection/OrderExecutionProjection.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OrderExecutionProjectionQueryService.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ProjectionIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ProjectionRebuildIntegrationTest.java"
relations:
  specifies: [/capabilities/order-query.md, /capabilities/event-publication.md]
---
# Order-Execution Projection

Each row of `order_execution_projection` is one execution together with its order **as of that fill**. A
consumer needs no join and no second message to know the order's state at that time. The entity is
`OrderExecutionProjectionRow`.

## Fields

`orderId` and `execId` identify a row.

| Group | Fields |
|---|---|
| Identity | `orderId`, `execId`, `rootOrderId`, `parentOrderId`, `leg` |
| Order | `clOrdId`, `sessionId`, `account`, `side`, `symbol`, `securityId`, `ordType`, `price`, `orderQty`, `settlCurrency`, `exDestination` |
| Execution | `lastQty`, `lastPx`, `execType`, `lastCapacity`, `lastMkt`, `transactTime`, `tradeDate` (UTC date of `transactTime`, or of the recording if there is none) |
| Order after the change | `cumQty`, `leavesQty`, `avgPx`, `state`, `orderVersion` |
| Record keeping | `projectedAt` |

## When rows change

`OrderExecutionProjection` writes the row in the command's transaction.

| Command | Effect |
|---|---|
| Fill | A new row |
| Bust or whack | The execution's row is updated to `execType` H, with the order after the bust |
| Correction | The correcting execution gets a row with `execType` G. The row of the corrected execution stays as it was |

After a correction, both rows are there, and a row does not name the execution it corrects. The published
message does, in `execRefId`.

A rebuild writes the same rows again from the event log ([Projections](../../architecture/concepts/projections.md#rebuild)).

## Who reads it

- `GET /api/query/executions` returns the rows ([Query API](../interfaces/query-api.md#fills-with-their-order)).
- The same record is published as `OrderExecution` on `oms_order_executions`
  ([Message API](../interfaces/message-api.md)).

## Related

- [Execution](execution.md), [Order Event](order-event.md)
