---
aliases: [domain/execution]
type: Domain Concept
title: "Execution"
description: "The fields of the Execution entity with their FIX tags: a fill reported by a venue, identified by orderId and execId, with its status APPLIED, BUSTED or CORRECTED."
tags: [executions, fills, entity, fix]
status: stable
updated: "2026-12-31T08:37:48Z"
entity: "Execution"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/common/model/Execution.java"
  - resource: "repo:oms-core/src/main/resources/db/changelog/003-event-sourcing-and-outbox.yaml"
  - resource: "repo:oms-core/src/main/resources/db/changelog/019-execution-instrument.yaml"
  - resource: "repo:oms-contracts/src/main/avro/Execution.avsc"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/execution/tasks/PersistExecutionTask.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/common/state/ExecutionStatusMachineConfig.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OrderEventAppender.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/EventSourcingIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ExecutionLifecycleIntegrationTest.java"
relations:
  specifies: [/capabilities/execution-processing.md]
---
# Execution

An execution (a fill, or trade) is a venue's report that part or all of an order traded: a quantity (`lastQty`) at a
price (`lastPx`). JPA entity `org.omslab.common.model.Execution`, table `executions`. How a fill is applied, busted or
corrected is on [Execution Reporting](../concepts/execution-reporting.md).

Only market orders have executions. A client order gets the totals of its market orders, but no rows of its own.

## Identity of a fill

A fill is identified by **`(orderId, execId)`**. The unique key `uq_executions_order_id_execid` and
`DeduplicateExecutionTask` refuse a second one
([FR-017](../../capabilities/functional-requirements/FR-017-reject-duplicate-execution.md)).

- **`execId` is the venue's**, unique per order only. The OMS stores it as sent and never parses it.
- **The exchange simulator** issues ULIDs that are the same whenever the same order message is worked again
  (`ExecIds`). A redelivered order therefore repeats its `execId`s, and the OMS refuses them.
- **`id`** is a database key and never the identity.

## Execution fields

| Field | FIX tag | Meaning |
|---|---|---|
| `orderId`, `execId` | 37, 17 | Identity; the column of `execId` is `execid` |
| `lastQty`, `lastPx` | 32, 31 | Quantity and price of this fill |
| `cumQty`, `leavesQty`, `avgPx` | 14, 151, 6 | The order's totals after this fill, computed by the OMS. `avgPx` is null on the oldest fills |
| `execType` | 150 | As the venue reported it; `G` on a correcting execution |
| `execRefId` | 19 | On a correcting execution: the `execId` that it replaces |
| `status` | none | `APPLIED`, `BUSTED` or `CORRECTED`; only `APPLIED` fills count |
| `orderVersion` | none | The order's version at the latest change of this execution: applied, busted or corrected |
| `appliedAtOrderVersion` | none | The order's version from which the fill counts |
| `reversedAtOrderVersion` | none | The order's version from which the fill no longer counts; the first one is kept. Empty while it counts |
| `rootOrderId` | none | Root of the [order tree](../concepts/order-tree.md), the Kafka key |
| `symbol`, `securityId`, `securityIdSource` | 55, 48, 22 | Instrument as the venue reported it |
| `lastCapacity`, `lastMkt` | 29, 30 | Capacity and venue of the fill |
| `transactTime` | 60 | Venue time |
| `dayOrderQty`, `dayCumQty`, `dayAvgPx`, `secondaryExecID`, `creationDate` | 424, 425, 426, 527, none | Never set |

The published record on `oms_executions` also carries the order's `account`, which the row does not have.

## Execution status

`ExecutionStatusMachineConfig` allows these changes:

| From | To | By |
|---|---|---|
| APPLIED | BUSTED | Bust or whack |
| APPLIED | CORRECTED | Correction |
| CORRECTED | BUSTED | In the machine, but no command does it: `ValidateExecutionLifecycleTask` needs an APPLIED execution |

- **The row is never overwritten.** It keeps what the venue reported; only `status`, `orderVersion` and
  `reversedAtOrderVersion` change.
- **A correction adds a row:** the correcting execution, `APPLIED`, with its own `execId`.
- **History:** the [order events](order-event.md) whose `exec_id` names the execution.
  `OrderReplayService.executionsAt` gives the executions that counted at a version of the order.

## Related

[Order](order.md), [Order Quantities](order-quantities.md),
[Execution Processing](../../capabilities/execution-processing.md), [Glossary](glossary.md)
