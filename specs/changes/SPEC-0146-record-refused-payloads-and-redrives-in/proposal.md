# Proposal — SPEC-0146: Record refused payloads and redrives in command log

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The audit trail is complete for applied commands and thin for the others. These are findings R-9
and R-11 of the
[architecture review](../../../oms-knowledge-base/architecture/assessments/architecture-review-2026-12-16.md).

- **The command log does not keep what a refused command asked for.** `CommandLogEntry` has the
  type, the ids, the source, the principal, the outcome and the reason, but no payload. An applied
  command's payload is in `order_events`. A refused or failed command's payload exists only in a
  log line and, for Kafka, in the topic until retention removes it.
- **A command refused for a missing role leaves no row.** `CommandAuthorizer` throws before the
  dispatcher runs, and `CommandController` says so: "a refused command is never dispatched or
  logged". It leaves one WARN line.
- **A redrive is audited by a log line only.** `RedriveAudit` writes one line and a counter. An
  operator replaying a command into the command topic is an audit fact that should outlive log
  retention.

If nothing is done, the question "what did this refused command ask for, and who sent it" cannot
be answered once the logs are gone.

## What Changes

- **`command_log` gets a `payload` column** holding the command as JSON, in the form the command
  API accepts.
  - It is filled for REFUSED, FAILED and FORBIDDEN rows.
  - It stays empty for APPLIED rows, whose command is in `order_events`.
- **A command refused for a missing role leaves a FORBIDDEN row** with the type, the order, the
  principal, the payload and the required role as the reason. The answer stays `403`.
- **A redrive leaves a row with the source `REDRIVE`**: the operator as principal, what was
  redriven (the outbox row, or the topic, partition and offset of the dead letter) and how the
  call ended. This holds for every redrive call, the unsuccessful ones included.
- **The query API shows the new facts.** `GET /orders/{orderId}/commands` returns the payload, the
  outcome `FORBIDDEN` and the source `REDRIVE` (additive).
- **oms-ui's order history** shows the two new values with a label of their own.
- Unchanged: the `[redrive]` log line and the counter `oms.admin.redrive`; the rule that a failing
  command-log write never changes a command's answer.

## Scope

### In scope

- The `payload` column and what fills it.
- The FORBIDDEN outcome and the REDRIVE source, in oms-core and in the query API.
- The display of both in oms-ui's order history.
- The knowledge-base pages on the command log and the audit trail.

### Out of scope

- **A request whose body cannot be read as a command** (malformed JSON, an unknown type). It never
  becomes a command, so there is nothing to log as one.
- **A Kafka record that cannot be decoded.** It goes to the dead-letter topic with its bytes, as
  today.
- **Payloads on APPLIED rows.**
- **A screen or an API that lists the command log across orders.** A FORBIDDEN or REDRIVE row
  without an order id is in the table and not yet served.
- **Replaying a command from the command log.** That is a mission-control ticket.
- **Masking fields of the payload.** The command log is served under the same entitlements as the
  order.

## Acceptance Criteria

- **AC-1** — Given a command over REST that the order's state does not allow, when it is refused,
  then its REFUSED row has a payload that is equal, field by field, to the command that was sent.
- **AC-2** — Given the same command over Kafka, when it is refused, then its REFUSED row has the
  source `KAFKA` and a payload equal to the command in the command API's form.
- **AC-3** — Given a command whose task throws, when it fails and its transaction rolls back, then
  a FAILED row with the payload exists.
- **AC-4** — Given a command that is applied, when its APPLIED row is read, then the payload is
  empty.
- **AC-5** — Given a principal without the role a command type needs, when it posts such a
  command, then the answer is `403` as today, exactly one FORBIDDEN row exists with the type, the
  order id, the principal, the payload and a reason that names the required role, and no event was
  written.
- **AC-6** — Given a dead-lettered command, when an operator redrives it, then one row with the
  source `REDRIVE` exists with the operator as principal, the topic, partition and offset, and the
  outcome of the call.
- **AC-7** — Given a redrive call for a record that does not exist, when it is refused, then a
  `REDRIVE` row records that outcome too.
- **AC-8** — Given a parked outbox row, when an operator redrives it, then one `REDRIVE` row names
  the outbox row and the operator.
- **AC-9** — Given a database that refuses the command-log write, when a command is refused, then
  the caller gets the same answer as with a working command log, and
  `oms_command_log_write_failures_total` rises by 1.
- **AC-10** — Given an order with a refused and a forbidden command, when
  `GET /orders/{orderId}/commands` is called by a caller entitled to the order, then both rows are
  returned with their payload, and the outcomes are `REFUSED` and `FORBIDDEN`.
- **AC-11** — Given a database with command-log rows from before the migration, when the migration
  has run, then those rows are unchanged and have an empty payload.
- **AC-12** — Given an order history in oms-ui with a FORBIDDEN command and a REDRIVE row, when it
  is shown, then each has its own label and the screen does not fail on the new values.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-contracts, oms-core, oms-ui, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | `oms-query-api.yml`: `CommandLogEntryDto` gains `payload`; the outcome enum gains `FORBIDDEN`; `CommandSource` gains `REDRIVE`. Additive, but a client with a closed enum must accept the new values (oms-ui, changed here). Avro: none |
| Data (tables, migrations) | One new Liquibase changelog (next free number): `command_log.payload` (jsonb, nullable); the new outcome and source values if the columns are constrained |
| Events / Kafka topics | None |
| Consumers (oms-ui, downstream) | oms-ui's order history. A contracts change also verifies the streaming service, the simulator and the price service |
| Knowledge base | The command-log page under `domain/model/`, `domain/interfaces/` (query API), `infrastructure/observability.md` (redrive runbook), `log.md` (R-9 and R-11 closed) |

## Open Questions

- [resolved] Should the query API return the payload? → yes. The command log of an order is
  already served to callers entitled to the order, and a later replay tool needs the payload.
- [resolved] A Kafka command that fails is retried, and each attempt writes a FAILED row. Does
  each row carry the payload? → assumption: yes. It keeps one rule for every row. The retention
  job already bounds the table; the design states the size of a retried command's rows.
- [resolved] What is the type of a REDRIVE row? → assumption: the type of the redriven command
  when it is known, otherwise the kind of redrive (outbox). The design fixes the columns.
- [resolved] Does a FORBIDDEN row need the dispatcher? → no. It is written where the role is
  checked, in its own short transaction, with the same failure rule as every command-log write.
- [deferred] Rows without an order id (a forbidden create, an outbox redrive) are not reachable
  through `GET /orders/{orderId}/commands`. → They are in the table for an auditor with database
  access. An endpoint across orders is its own ticket.
