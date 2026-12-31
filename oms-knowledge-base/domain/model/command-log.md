---
aliases: [domain/command-log]
type: Domain Concept
title: "Command Log"
description: "The command_log table: one row for every command received over REST, Kafka or from a job, with its outcome (applied, refused, forbidden, failed), reason and payload, and one for every operator redrive."
tags: [audit, command, entity]
status: stable
updated: "2026-12-31T08:37:48Z"
entity: "CommandLogEntry"
generated: { by: claude-code/claude-opus-5-5, at: "2026-11-14T12:00:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/model/CommandLogEntry.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/command/CommandDispatcher.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/commandlog/CommandLogWriter.java"
  - resource: "repo:oms-core/src/main/resources/db/changelog/013-command-log.yaml"
  - resource: "repo:oms-core/src/main/resources/db/changelog/032-command-log-payload.yaml"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/api/CommandController.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/admin/RedriveAudit.java"
  - resource: "repo:oms-contracts/src/main/openapi/oms-query-api.yml"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/CommandLogIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/CommandLogKafkaIntegrationTest.java"
relations:
  specifies: [/capabilities/order-query.md, /capabilities/event-sourcing-and-replay.md]
---
# Command Log

The [event log](order-event.md) records what a command changed. The command log records the ask: every command
the OMS received and what became of it, also when it was refused or failed and changed nothing. It answers
questions such as "did the venue's cancel reach us, and why was it refused?".

## Structure

Table `command_log`, entity `CommandLogEntry`, one row per **attempt**.

| Field | Meaning |
|---|---|
| `commandId` | The command's id, when it had one. Not unique: a retried Kafka command has one row per attempt |
| `type` | The command type, for example `OrderCancelRequestCmd` |
| `orderId` | The order it named. Empty for a create that was refused, because it never got an id |
| `receivedAt` | When it reached the OMS |
| `source` | `REST`, `KAFKA`, `SCHEDULER`, or `REDRIVE` for an [operator's redrive](#redrive-rows) |
| `principal` | Who sent it: the token's user, the producer in the Kafka header, or the job |
| `outcome` | `APPLIED`, `REFUSED`, `FORBIDDEN` (the role is missing; REST only) or `FAILED` (an exception) |
| `reason` | Why it was not applied |
| `orderVersion` | The version of the order after the command, when applied |
| `payload` | What was sent, when it was not applied |
| `loggedAt` | When the row was written |

`commandId`, `orderId` and `principal` are cut to 255 characters, `type` to 64 and `reason` to 1000. Control
characters are replaced (in `reason` only NUL), so that no sender can prevent its own row. The table has indexes
on `(order_id, received_at)` and on `command_id`.

### Payload

A command that was not applied is in no event, so its row keeps it as JSON, in the form the command API accepts.
An applied command is the `command` of its [event](order-event.md), and its row has no payload.

A payload longer than 32,768 characters, or with a NUL character, is not stored. The row is written all the
same, and its reason says so.

### Redrive rows

Every operator redrive that reaches the service leaves one row. It records the call. A redriven command gets a
row of its own when it is consumed.

| Field | Value |
|---|---|
| `source`, `type` | `REDRIVE`; `OutboxRedrive` or `CommandRedrive` |
| `principal` | The operator |
| `orderId` | The order of the outbox message. Empty for a dead letter, which is not decoded |
| `outcome` | `APPLIED` when redriven; `REFUSED` for `NOT_FOUND`, `NOT_PARKED` and `NOT_REDRIVABLE`; `FAILED` for `UNAVAILABLE` and `ERROR` |
| `reason` | The redrive's own outcome and its target, `outbox/<id>` or `<topic>/<partition>/<offset>` |
| `payload` | `kind`, `target`, `result` and `detail` |

## How it is written

`CommandDispatcher` handles every command and has its outcome logged by `CommandLogWriter`.

| Outcome | When the row is written |
|---|---|
| Applied | In the command's transaction, so it exists exactly when the change does |
| Refused | After the rollback, in a transaction of its own |
| Failed | After the rollback, in a transaction of its own; then the exception goes on |
| Forbidden | By the command controller, before the 403 is answered; the command is never dispatched |

A command held behind a dead-lettered one is `REFUSED` with the reason
`Held behind <topic>/<partition>/<offset>`.

If the row of an applied command cannot be written, the command fails and rolls back. If any other row cannot be
written, the answer to the sender stands, and `oms.command_log.write_failures` counts it.

## What is not logged

Four kinds of commands leave no row.

- A Kafka record that cannot be decoded, or whose type is no command of the OMS. The dead-letter topic has it.
- A REST request that breaks the contract or has no valid token.
- A command that got no database connection within the time limit.
- A command whose commit failed in the database after everything was written.

## Reading it

`GET /api/query/orders/{orderId}/commands` returns the rows of one order, oldest first
([Query API](../interfaces/query-api.md#order-command-log)).

## Known gaps

Rows without an order id, such as a refused create, are in the table only: no endpoint returns them, and
[retention](../../architecture/concepts/retention-and-archive.md), which deletes by order, never removes them
([technical-debt register](../../architecture/technical-debt/technical-debt-register.md)).

## Related

- [Order Event](order-event.md), [Error Handling](../../framework/exception-handling.md)
- [Idempotence](../../architecture/concepts/idempotence.md),
  [FR-010 Deduplicate commands](../../capabilities/functional-requirements/FR-010-deduplicate-lifecycle-commands.md)
