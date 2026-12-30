---
aliases: [oms-concepts/projections]
type: Specification
title: "Projections"
description: "Read models that oms-core writes in the same transaction as the order change: the Projection interface, when projections run, the order_execution projection, how to write one, and how to rebuild one from the event log."
tags: [projections, read-model, rebuild, event-sourcing, order-execution]
status: stable
updated: "2026-12-28T23:09:57Z"
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/projection/Projection.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/projection/OrderExecutionProjection.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/projection/ProjectionRebuilder.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/projection/ProjectionsEndpoint.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/execution/tasks/ProjectTask.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ProjectionIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ProjectionRebuildIntegrationTest.java"
relations:
  specifies: [/capabilities/order-query.md, /capabilities/failure-recovery.md]
  decidedBy: [ADR-008]
---
# Projections

A projection is a read model computed from one order change: the order after the change, the execution that
caused it and the event's version. It is written in the command's transaction, so it is never behind the order.
It needs nothing but the event log and the executions, so it can be rebuilt at any time.

## The interface

`Projection` in `org.omslab.core.projection` has four methods.

| Method | Purpose |
|---|---|
| `name()` | Selects the projection for a rebuild and tags its metrics |
| `table()` | The table that holds its rows |
| `project(context)` | Writes the rows of one change and returns the messages to publish |
| `retainOnly(fills)` | Ends a rebuild: deletes the rows that no execution reproduced |

A projection is named after its subject, and its table is `<subject>_projection`. `ProjectionIntegrationTest`
checks this for every projection.

## When projections run

`ProjectTask` runs every projection in two pipelines: fills, and busts, whacks and corrections. It comes after
the event is appended, because it needs the version. See
[Task Orchestrator and Pipelines](../../framework/task-orchestrator.md#tasks-of-each-pipeline).

A projection that throws fails the command, and everything rolls back. Creates, acknowledgements and other
lifecycle commands run no projections.

## Messages of a projection

The messages that `project` returns go to the outbox as `PROJECTION` rows. Unlike the rows for orders and
fills, they carry their payload: the Avro bytes, the record's name and the id of the schema they were
written with. The relay reads them with that schema, so a compatible change of the record between staging and
publishing does no harm.

A row whose schema id was not yet known when it was staged is read with the current schema. Before deploying an
incompatible change, let the relay publish all pending `PROJECTION` rows.

## The order_execution projection

`order_execution` is the only projection today. Its table `order_execution_projection` has one row per
execution, with the order as of that fill. A bust or whack updates the row. A correction adds a row for the
correcting execution and leaves the corrected one's row as it was. The same record is published on
`oms_order_executions`, so row and message cannot differ. The fields are on
[Order-Execution Projection](../../domain/model/order-execution-projection.md); it is read through
`GET /api/query/executions`.

## Rebuild

`POST /actuator/projections/{name}/rebuild` fills a projection again from the event log, for example
`POST /actuator/projections/order_execution/rebuild`. It needs the role `oms-ops` and runs on oms-core only.
Run it after deploying a new projection or fixing a bug in one.

In one transaction, `ProjectionRebuilder`:

1. locks the projection's table;
2. projects every fill, bust, whack and correction in the log again, updating rows in place so that they keep
   their ids and the replica stays equal;
3. deletes the rows that no execution reproduced.

It publishes nothing. An event without a matching execution fails the rebuild and leaves the table as it was.

| Answer | When |
|---|---|
| 200 with `projection` and `rows` | Done; the timer `oms.projection.rebuild` has the duration |
| 404 | No projection has this name |
| 500 with `error` | An event did not fit its executions; nothing changed |

**Effect on trading.** A fill that arrives meanwhile fails after the lock timeout of 3 s: REST answers 409, and
Kafka retries it until the rebuild is done. The rebuild lifts the statement limit for itself, but must get the
table lock within the lock timeout. See
[Bounded waits](../patterns/transaction-handling.md#bounded-waits) and
[Observability](../../infrastructure/observability.md#database-waits-lock-statement-and-pool-timeouts).

## Writing a projection

1. Add the table in a new Liquibase changelog, with a unique key that identifies a row.
2. Implement `Projection` as a Spring component. Write by the unique key, so that projecting twice gives the
   same row. Use only the context, so that a rebuild gives the same result.
3. Rebuild it once after the deployment, to fill it for existing orders.

## Known gaps

- A rebuild does not publish messages again.
- A projection sees only executions. One that needs creates or acknowledgements needs `ProjectTask` in those
  pipelines.
