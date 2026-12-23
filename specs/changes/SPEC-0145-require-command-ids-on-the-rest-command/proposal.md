# Proposal — SPEC-0145: Require command ids on the REST command API

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

A REST client that retries after a timeout can apply a command twice. This is finding R-6 of the
[architecture review](../../../oms-knowledge-base/architecture/assessments/architecture-review-2026-12-16.md).

- **`commandId` is optional on REST.** The command API requires only `type`
  (`oms-cmd-api.yml`, schema `Command`). `DeduplicateCommandTask` skips a command without a
  `commandId` and relies on the order's state.
- **The state does not catch every repeat.** The task's own comment gives the case: after a cancel
  request and a cancel reject the order is LIVE again, so a resent cancel request is accepted a
  second time. A client that retries after a timeout is in that case.
- **`correlationId` is optional too.** `OrderEventAppender` stores what the command carries, or
  nothing. Without it the command's trace and the relay's publish trace cannot be joined
  ([Logging and Tracing](../../../oms-knowledge-base/architecture/patterns/logging-and-tracing.md)).
- **One meaning, two answers.** A resent `commandId` answers `409 duplicate-command`. A fill resent
  with the same `execId` is refused as a plain refusal with `400`.

Kafka commands already carry both ids in their header. On REST, oms-ui and mission control send
only creates today. The request templates send lifecycle commands, some without a `commandId`.

If nothing is done, a network timeout on a cancel or a replace can change an order twice, and the
caller cannot tell a repeat from an error.

## What Changes

- **BREAKING: `commandId` is required on every command except `OrderCreateCmd`.** A command
  without it is answered `400` with a validation problem that names the field. It breaks every
  REST client that sends lifecycle, placement or execution commands without a `commandId`. In this
  repository those are the `.http` request templates, changed here. oms-ui and mission control
  send only creates and are not affected.
- **A create needs none.** It stays identified by `(sessionId, clOrdId)`.
- **A repeated `commandId` on the same order answers `409 duplicate-command`**, whatever state
  the order is in, as today when the id is sent.
- **A fill resent with the same `execId` answers `409 duplicate-command`**, not `400`. On Kafka
  it stays acknowledged as a repeat.
- **oms-core sets a `correlationId` when the caller sends none.** The event and the outbox row
  carry it, and with the row the relay's publish span. A `correlationId` the caller sends is kept unchanged.
- **The request templates send the ids.** Every command other than a create in
  `tools/api-templates/*.http` and `oms-core/rest.http` carries a `commandId`.
- The contract changes first, in oms-contracts.

## Scope

### In scope

- The command API contract: `commandId` required, the `409` answer for a repeated fill documented.
- oms-core: the validation answer, the repeated-fill answer, the generated `correlationId`.
- The request templates in this repository (`tools/api-templates`, `oms-core/rest.http`).
- The knowledge-base pages on the command API and idempotency.

### Out of scope

- **oms-ui and mission control.** They send only creates over REST, which need no `commandId`.
  The cancel and replace actions planned for oms-ui are their own ticket; they must send one
  `commandId` per user action and the same one when that action is retried.
- **An `Idempotency-Key` header.** See Open Questions.
- **The Kafka commands.** Their header already carries both ids. The simulator's accept gets a
  stable id in SPEC-0151.
- **Comparing the payload of a repeat with the original.** A repeated `commandId` is refused as a
  duplicate even if its content differs.
- **Returning the first answer again for a repeat.** The answer is `409`, not a replay of the
  original response.
- **The developer cockpit's API Explorer.** It builds requests from the contract and will show the
  field as required; its own templates live in its repository.

## Acceptance Criteria

- **AC-1** — Given a cancel request without a `commandId`, when it is posted to the command API,
  then the answer is `400` with a problem detail that names `commandId`, and the order and its
  event log are unchanged. The same holds for every command type except `OrderCreateCmd`.
- **AC-2** — Given an `OrderCreateCmd` without a `commandId`, when it is posted, then it is
  accepted with `201` as today, and a resend with the same `sessionId` and `clOrdId` gets the
  answer it gets today.
- **AC-3** — Given a cancel request that was applied and then rejected by the venue, so that the
  order is LIVE again, when the same cancel request is posted again with the same `commandId`,
  then the answer is `409 duplicate-command`, and the order has no new event.
- **AC-4** — Given two identical commands with the same `commandId` posted at the same time, when
  both have been answered, then exactly one was applied, the other got `409`, and the order has
  exactly one event for that `commandId`.
- **AC-5** — Given a fill that was applied, when a fill with the same `orderId` and `execId` and a
  different `commandId` is posted, then the answer is `409 duplicate-command` and the order's
  quantities are unchanged. Over Kafka the same fill is acknowledged as a repeat, as today.
- **AC-6** — Given a command posted without a `correlationId`, when it is applied, then its event
  has a `correlation_id`, and the outbox row carries the same value.
- **AC-7** — Given a command posted with a `correlationId`, when it is applied, then the event and
  the outbox row carry exactly that value.
- **AC-8** — Given the command API contract, when its schemas are checked, then every command
  schema except `OrderCreateCmd` lists `commandId` as required, and `OrderCreateCmd` does not.
- **AC-9** — Given the request templates under `tools/api-templates` and `oms-core/rest.http`, when
  their request bodies are checked, then every command other than an `OrderCreateCmd` carries a
  `commandId`.
- **AC-10** — Given a create posted as oms-ui, mission control and the smoke-test scripts post it,
  without a `commandId`, when it is applied, then the answer is `201` and the event carries a
  `correlation_id`.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-contracts, oms-core, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | `oms-cmd-api.yml`: `commandId` required on every command schema except `OrderCreateCmd` (**BREAKING**); `409` documented for a repeated fill. Avro: none |
| Data (tables, migrations) | None. `order_events.command_id` and `correlation_id` exist |
| Events / Kafka topics | None. The published messages have no correlation id field; the id is on the event, the outbox row and the publish span |
| Consumers (oms-ui, downstream) | `tools/api-templates/*.http` and `oms-core/rest.http` send the ids. oms-ui, mission control and the scripts under `oms-core/scripts` send only creates and are unchanged. A contracts change also verifies the streaming service, the simulator and the price service |
| Knowledge base | `domain/interfaces/command-api.md`, the idempotency sections of the Kafka and transaction patterns, `log.md` (R-6 closed) |

## Open Questions

- [resolved] A required `commandId` in the body, or an `Idempotency-Key` header? → the body. It is
  the mechanism the Kafka commands already use, it is stored on the event and in the command log,
  and it survives a replay of the stored command. A header would be a second way to say the same
  thing and would be lost wherever the command is kept.
- [resolved] Why is the create exempt? → It has its key, `(sessionId, clOrdId)`, with a unique
  constraint. Requiring a second id would break every order entry client for no gain.
- [resolved] What value does a generated `correlationId` have? → assumption: the root order id of
  the order the command belongs to, which is what the contract's description of the field says.
  The design confirms it for a create, where the id is assigned by oms-core.
- [resolved] Does a repeat with different content get `409` too? → yes. The id identifies the
  command. A client that wants a different command sends a new id.
- [deferred] Should the API version change with this breaking change? → The API has one consumer
  set, all in this repository and all changed here. A version bump is decided when an outside
  client exists.
- [resolved] Which clients in this repository are affected? → only the request templates. oms-ui
  and mission control send only creates over REST (checked 2026-12-19), so the criterion on a
  retried cancel in oms-ui is replaced by one on the templates, and both modules leave the scope.
- [resolved] Does the published message carry the correlation id? → no. `OrderMessage` and
  `Execution` have no such field, and adding one is a contract change outside this ticket. AC-6 and
  AC-7 therefore speak of the event and the outbox row. Checked 2026-12-19.
