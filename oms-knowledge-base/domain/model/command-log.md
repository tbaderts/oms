---
aliases: [domain/command-log]
type: Domain Concept
title: "Command Log"
description: "Every command the OMS receives, from REST, Kafka or its own scheduler, and what became of it: applied, refused, forbidden or failed; and every operator redrive."
tags: [audit, command, entity]
status: draft
updated: "2026-12-25T17:04:29Z"
entity: "CommandLogEntry"
generated: { by: claude-code/claude-opus-5-5, at: "2026-11-14T12:00:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/example/oms/model/CommandLogEntry.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/command/CommandDispatcher.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/commandlog/CommandLogWriter.java"
  - resource: "repo:oms-core/src/main/resources/db/changelog/013-command-log.yaml"
  - resource: "repo:oms-core/src/main/resources/db/changelog/032-command-log-payload.yaml"
  - resource: "repo:oms-core/src/main/java/org/example/oms/api/CommandController.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/admin/RedriveAudit.java"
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
| `source` | `REST`, `KAFKA`, `SCHEDULER`, or `REDRIVE` for an [operator's redrive](#redrive-rows) |
| `principal` | Who sent it: on REST the authenticated caller the bearer token names (`preferred_username`, else `sub`; SPEC-0097), the Kafka header's `producer`, or `oms-core:end-of-day` / `oms-core:expiry`. Null on REST commands logged before SPEC-0097 |
| `outcome` | `APPLIED`, `REFUSED` (invalid, not allowed in the order's state, or a duplicate), `FORBIDDEN` (the caller lacks the role its type needs; REST only, SPEC-0146) or `FAILED` (an exception) |
| `reason` | Why it was refused, forbidden (it names the roles needed) or failed |
| `eventVersion` | The version of the event it appended, when applied |
| `payload` | What was sent, as JSON (SPEC-0146); see [Payload](#payload). Empty for an applied command and for rows written before SPEC-0146 |
| `loggedAt` | When the row was written |

`commandId`, `orderId`, `principal` and `type` are stored as their columns can hold them: cut to 255
characters (`type` to 64), control characters replaced by `_`, so that no sender can lose its own row
with what it sends. The reason of a command refused for its lengths names the field (SPEC-0150).

Indexes: `(order_id, received_at)` for the per-order read, `command_id` for lookups by id.

### Payload

A command that was not applied is in no event, so its row keeps it: the payload of a `REFUSED`,
`FORBIDDEN` or `FAILED` row is the command as the command API accepts it, over Kafka too. An applied
command is in the `transaction` of its [event](order-event.md), and its row has no payload.

No payload is stored when its JSON is longer than 32,768 characters, contains a NUL character (which
PostgreSQL's `jsonb` refuses) or cannot be written. The row is written all the same, and its reason ends
with `(payload … not stored)`, which names the cause.

### Redrive rows

Every call of an operator redrive that reaches the service leaves one row (SPEC-0146). It records the
call, not a command; a redriven command is logged again when it is consumed.

| Field | Value |
|---|---|
| `source`, `type` | `REDRIVE`; `OutboxRedrive` or `CommandRedrive` (a dead letter) |
| `principal` | The operator |
| `orderId` | The order of the outbox row. Null for a dead letter, which is handled as bytes and not decoded |
| `outcome` | `APPLIED` when redriven; `REFUSED` for `NOT_FOUND`, `NOT_PARKED`, `NOT_REDRIVABLE`; `FAILED` for `UNAVAILABLE`, `ERROR` |
| `reason` | The redrive's own outcome and the target, `outbox/<id>` or `<topic>/<partition>/<offset>`, then what else is known |
| `payload` | `kind`, `target`, `result` and `detail` |
| `commandId`, `eventVersion` | Null |

## How it is written

Every entry point (the REST command API, the Kafka command listener and the scheduled end-of-day and
expiry jobs) hands its command to `CommandDispatcher`. That is the one place commands are routed and
their outcome logged:

- **Applied**: the row is written in the command's own transaction, so it exists exactly when the
  change committed.
- **Refused**: the command's transaction rolls back; then the row is written in a transaction of
  its own, so it survives. Over Kafka a refused fact of the venue that is not a repeat is then
  dead-lettered (SPEC-0135): the row has the reason and the command, the dead letter the original record.
  A command held behind a dead-lettered one (SPEC-0149) is logged the same way, with the reason
  `Held behind <topic>/<partition>/<offset>`.
- **Forbidden** (REST only): written by the command controller, in a transaction of its own, before the
  `403` is answered. The command is never dispatched.
- **Failed**: the same as refused, then the exception goes on to the entry point (REST answers it, Kafka retries
  and dead-letters it).

A `REFUSED` or `FAILED` row is written only after the command's transaction has ended (SPEC-0137).
The order is no longer locked by then, and the command never holds two connections: over Kafka and
from the scheduled jobs its connection is back in the pool, and a REST request writes the row on the
connection its request already holds. So the row is written even when the pool is nearly used up;
before SPEC-0137 a refusing command waited for a second connection while it held the order lock.
If the rollback itself fails, the row is still written: for a failure the command's exception goes
on with the rollback's attached, for a refusal the caller gets the rollback's error.

If writing a refused, forbidden, failed or redrive row itself fails, the answer stands; the failure is logged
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
returns the order's rows oldest first, as `CommandLogEntryDto`, payload included, to a caller entitled to
the order.

Rows without an order id (a refused or forbidden create, a dead-letter redrive, a redrive of an unknown
outbox row) are in the table only: no endpoint serves them, and
[retention](../../architecture/concepts/retention-and-archive.md), which deletes by order, never removes
them ([TD-24](../../architecture/technical-debt/technical-debt-register.md)).

## Related

- [Order Event](order-event.md), [FR-010 Deduplicate commands](../../capabilities/functional-requirements/FR-010-deduplicate-lifecycle-commands.md)
- [Error Handling](../../framework/exception-handling.md) (`urn:oms:error:duplicate-command`)
