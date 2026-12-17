---
aliases: [domain/command-log]
type: Domain Concept
title: "Command Log"
description: "Every command the OMS receives, from REST, Kafka or its own scheduler, and what became of it: applied, refused or failed."
tags: [audit, command, entity]
status: draft
updated: "2026-12-17T15:00:00Z"
entity: "CommandLogEntry"
generated: { by: claude-code/claude-opus-5-5, at: "2026-11-14T12:00:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/example/oms/model/CommandLogEntry.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/command/CommandDispatcher.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/commandlog/CommandLogWriter.java"
  - resource: "repo:oms-core/src/main/resources/db/changelog/013-command-log.yaml"
  - resource: "repo:oms-contracts/src/main/openapi/oms-query-api.yml"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/CommandLogIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/CommandLogKafkaIntegrationTest.java"
---
# Command Log

The [order event log](order-event.md) records what a command **changed**. The command log records
the **ask**: every command the OMS received and what became of it, including the ones that were
refused or failed and so changed nothing (SPEC-0046). It answers "did the venue's cancel reach us,
and why was it refused?" from the database instead of the application logs.

## Structure

Table `command_log`, entity `CommandLogEntry`, one row per **attempt**:

| Field | Meaning |
|---|---|
| `commandId` | The command's commandId, when it had one. Not unique: a retried Kafka command is logged once per attempt |
| `type` | The command type, e.g. `OrderCancelRequestCmd` |
| `orderId` | The order it named. Null for an `OrderCreateCmd` that was refused, which never got an order id. For a failed command it is read from the command before any processor ran, as the type's `CommandRegistry` entry declares (SPEC-0106); `ExecutionCreateCmd` names it in `execution.orderId`. Null for a command type with no registry entry (unsupported) |
| `receivedAt` | When it crossed the OMS boundary (also the SLA checkpoint) |
| `source` | `REST`, `KAFKA` or `SCHEDULER` |
| `principal` | Who sent it: on REST the authenticated caller the bearer token names (`preferred_username`, else `sub`; SPEC-0097), the Kafka header's `producer`, or `oms-core:end-of-day` / `oms-core:expiry`. Null on REST commands logged before SPEC-0097 |
| `outcome` | `APPLIED`, `REFUSED` (invalid, not allowed in the order's state, or a duplicate) or `FAILED` (an exception) |
| `reason` | Why it was refused or failed |
| `eventVersion` | The version of the event it appended, when applied |
| `loggedAt` | When the row was written |

Indexes: `(order_id, received_at)` for the per-order read, `command_id` for lookups by id.

## How it is written

Every entry point (the REST command API, the Kafka command listener and the scheduled end-of-day and
expiry jobs) hands its command to `CommandDispatcher`. That is the one place commands are routed and
their outcome logged:

- **Applied**: the row is written in the command's own transaction, so it exists exactly when the
  change committed.
- **Refused**: the command's transaction rolls back; then the row is written in a transaction of
  its own, so it survives. Over Kafka a refused fact of the venue that is not a repeat is then
  dead-lettered (SPEC-0135): the row has the reason, the dead letter the payload.
- **Failed**: the same, then the exception goes on to the entry point (REST answers it, Kafka retries
  and dead-letters it).

A `REFUSED` or `FAILED` row is written only after the command's transaction has ended (SPEC-0137).
The order is no longer locked by then, and the command never holds two connections: over Kafka and
from the scheduled jobs its connection is back in the pool, and a REST request writes the row on the
connection its request already holds. So the row is written even when the pool is nearly used up;
before SPEC-0137 a refusing command waited for a second connection while it held the order lock.
If the rollback itself fails, the row is still written: for a failure the command's exception goes
on with the rollback's attached, for a refusal the caller gets the rollback's error.

If writing a refused or failed row itself fails, the command's answer stands; the failure is logged
and counted in `oms.command_log.write_failures`.

An applied command's writes, including its APPLIED row, are flushed before the dispatch returns.
A failure there is still logged `FAILED` before the command rolls back. Two cases leave no row:

- a failure of the database commit itself, after a successful flush;
- a command that gets no connection from the pool within the connection timeout (SPEC-0136). Its
  transaction never begins, so there is nothing to write a row with. Over Kafka the attempt is
  counted in `oms.commands.consumed{outcome="failed"}` and retried; over REST the caller gets
  `500` ([Transaction Handling](../../architecture/patterns/transaction-handling.md#bounded-waits)).

Not logged: Kafka records that cannot be decoded, or whose type has no command-API model (a quote,
a bust until SPEC-0030). They are not commands the OMS can process; their trace is the dead-letter
topic.

## Reading it

`GET /api/query/orders/{orderId}/commands` (`getOrderCommands`, [Query API](../interfaces/query-api.md))
returns the order's rows oldest first, as `CommandLogEntryDto`.

## Related

- [Order Event](order-event.md), [FR-010 Deduplicate commands](../../capabilities/functional-requirements/FR-010-deduplicate-lifecycle-commands.md)
- [Error Handling](../../framework/exception-handling.md) (`urn:oms:error:duplicate-command`)
