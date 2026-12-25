---
aliases: [domain/execution]
type: Domain Concept
title: "Execution"
description: "A fill reported by a venue against an order, persisted in the executions table, identified by (orderId, execId) and carrying the order's average price as of that fill."
tags: [execution, fill, entity]
status: draft
updated: "2026-12-24T18:30:00Z"
entity: "Execution"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/example/common/model/Execution.java"
  - resource: "repo:oms-core/src/main/resources/db/changelog/003-event-sourcing-and-outbox.yaml"
  - resource: "repo:oms-core/src/main/resources/db/changelog/019-execution-instrument.yaml"
  - resource: "repo:oms-contracts/src/main/avro/Execution.avsc"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/execution/tasks/PersistExecutionTask.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/EventSourcingIntegrationTest.java"
---
# Execution

An execution is a venue's report that part or all of an order traded: a quantity (`lastQty`) at a
price (`lastPx`). Applying it changes the order's quantities and possibly its state (see
[Execution Processing](../../capabilities/execution-processing.md)).

## Persistence

- Table `executions`, entity `org.example.common.model.Execution`, index on `order_id`.
- **Uniqueness**: constraint `uq_executions_order_id_execid` on `(order_id, execid)`, and
  `DeduplicateExecutionTask` checks `existsByOrderIdAndExecId` first, so a redelivered execution is
  refused as `Execution already applied` without changing anything ([FR-017](../../capabilities/functional-requirements/FR-017-reject-duplicate-execution.md)).

## Fields

| Field | Meaning |
|---|---|
| `orderId`, `execId` | The business key of a fill: the order it belongs to and the venue's execution id, unique per order only (column `execid`; the Java field was `execID` before SPEC-0041). The OMS keeps whatever `execId` a venue sends and never parses it. Since SPEC-0087 the exchange simulator issues 26-character ULIDs, deterministic per fill: the time part is the `transactTime` of the new-order (UNACK) message and the random part comes from a SHA-256 of `orderId` + fill number. A redelivered order therefore repeats its execIds, which the uniqueness check refuses. Before SPEC-0087 the simulator used `<orderId>-F<n>` |
| `id`, `secondaryExecID` | Database surrogate key (never the identity: the blotters key rows by `orderId` + `execId`); secondary venue id, not populated. The `execution_id` column is unmapped since SPEC-0041 |
| `lastQty`, `lastPx` | Quantity and price of this fill |
| `cumQty`, `leavesQty` | Order totals after this fill, as computed by the OMS |
| `avgPx` | The order's volume-weighted average price after this fill: Σ(lastQty × lastPx) over its `APPLIED` fills ÷ `cumQty`, scale 8, HALF_EVEN, computed from the order's running `notional` (SPEC-0143) by `CalculateOrderQuantitiesTask` (SPEC-0041; busted and corrected fills excluded since SPEC-0044). Null for fills stored before SPEC-0041 |
| `status` | `APPLIED`, `BUSTED` or `CORRECTED` (SPEC-0044). Only `APPLIED` fills count. Transitions are `ExecutionStatusMachineConfig`: APPLIED → BUSTED (bust, whack), APPLIED → CORRECTED, CORRECTED → BUSTED |
| `orderVersion` (`order_version`) | The order event version that applied the fill. Backfilled for older fills from the order-execution projection, else from the fill event |
| `bustedAtVersion` (`busted_at_version`) | The event version from which the fill no longer counts: its bust, whack or correction. The first one is kept |
| `rootOrderId` (`root_order_id`) | The order tree's root, the Kafka key, so a message about the fill needs no join. Indexed |
| `account` (on the published record only) | Not stored on the fill: `oms_executions` records carry the order's `account` as of the fill, so a consumer can filter fills by account without reading orders (SPEC-0105). Absent on records written before |
| `execRefId` (`exec_ref_id`) | FIX ExecRefID (19): on a correcting execution, the `execId` it replaces (SPEC-0030). Also on the published records of a bust or whack (ExecType H), naming the execution taken off |
| `dayOrderQty`, `dayCumQty`, `dayAvgPx` | Not populated |
| `execType`, `lastCapacity`, `lastMkt` | FIX ExecType, capacity and venue of the fill |
| `symbol`, `securityId`, `securityIdSource` (`symbol`, `security_id`, `security_id_source`) | The FIX Instrument block (55, 48, 22) as the venue reported it (SPEC-0069). A fill must carry `symbol` or `securityId`, matching its order's ([Execution Processing](../../capabilities/execution-processing.md)). Fills stored earlier were backfilled from their order; one whose order was already deleted by retention has none |
| `transactTime`, `creationDate` | Venue time of the fill; time the OMS stored it |

The `executions` row is the execution's current state; its history is in
[the order's event log](order-event.md), in events whose `exec_id` names it (SPEC-0044):
- **Fill.** A fill writes `status` `APPLIED`, `order_version` and `root_order_id`.
- **Bust, correction or whack.** `OrderEventAppender.appendExecutionLifecycleEvent` sets
  `status` and `busted_at_version`. It refuses an unknown execution or a transition the status
  machine does not allow, such as a second bust.
- **Stored ExecType.** The row keeps the ExecType the venue reported. A bust or whack is published as a
  copy with ExecType `H` and `execRefId` = itself, carrying the order's quantities after the change.
- **Correction** (SPEC-0030). The corrected execution becomes CORRECTED, and the correcting execution is
  a new row: its own `execId`, ExecType `G`, `execRefId` = the original, APPLIED from the
  `EXEC_CORRECT` event's version. Bust the correcting execution, not the corrected one.
- **Commands.** `ExecutionBustCmd`, `ExecutionWhackCmd` and `ExecutionCorrectCmd`; see
  [Execution Processing](../../capabilities/execution-processing.md).

## Related

- [Order](order.md), [Order Quantities](order-quantities.md), [Glossary](glossary.md)
