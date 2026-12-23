# Proposal — SPEC-0150: Refuse over-long command strings before the database

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

A command whose string value is longer than its column fails in the database instead of being
refused at the boundary. The independent review of SPEC-0134 found it (finding 1, 2026-12-17).

- **The contract sets almost no upper length.** `oms-cmd-api.yml` has nine `maxLength` entries:
  the three ids on `Command` and a few fields of the create. `sessionId`, `clOrdId`, the order's `text`,
  `execId`, `lastMkt` and other strings have none. The Avro commands cannot state a length at all.
- **The columns are `VARCHAR(255)` or shorter.**
- **Since SPEC-0134 such a value is a fault, not a refusal.**
  - On REST the answer is `500`, where `400` is right: the caller sent a bad value.
  - On Kafka the record is retried for the whole retry window, two minutes, and holds its
    partition for that time before it is dead-lettered. Every command behind it waits.

One over-long string from one client can therefore stall a partition for two minutes, and repeat
it with every such record.

If nothing is done, a client mistake keeps looking like a server fault and costs every order on
the partition.

## What Changes

- **Every string of every command has a maximum length in the contract.** The limit is the length
  of the column the value is stored in. So no value that is stored today is refused.
- **A longer value is refused as a validation error on both entry paths.**
  - REST answers `400` with a validation problem that names the field and its limit.
  - On Kafka the command is refused without a retry. It is logged as REFUSED in the command log
    with the field named. A client request is acknowledged. A venue fact is kept as a dead letter
    at once, as SPEC-0135 keeps every refused venue fact.
- **One set of limits serves both paths.** The Kafka path is checked against the limits of the
  command API contract, not against a second list.
- **The build fails when a column and its limit drift apart.** A test compares the limit of each
  command string with the length of the column it is stored in.
- **A database data exception is dead-lettered at once.** The error policy treats SQLState class
  22 (a value too long, out of range or of the wrong form) as not retryable: on Kafka the record
  goes to the dead-letter topic on its first failure. This is the net for whatever validation
  misses.

## Scope

### In scope

- `maxLength` on every command string in `oms-cmd-api.yml` and the shared schemas the commands
  use.
- The validation of both entry paths in oms-core.
- The drift test.
- The classification of SQLState class 22 in oms-kafka-errors.
- The knowledge-base pages on the command API, validation and the error policy.

### Out of scope

- **Widening columns.** The limits follow the columns as they are.
- **Numeric ranges and formats** (a quantity above the column's precision, a malformed date). Only
  string lengths.
- **The query API's parameters.**
- **A length in the Avro schemas.** Avro has no such constraint; the Kafka path is validated in
  oms-core.
- **Minimum lengths and patterns.**

## Acceptance Criteria

- **AC-1** — Given a create over REST whose `clOrdId` is one character longer than its limit, when
  it is posted, then the answer is `400` with a problem detail that names `clOrdId` and the limit,
  and no order, event or outbox row was written.
- **AC-2** — Given a create whose `clOrdId` is exactly at its limit, when it is posted, then it is
  accepted and stored unchanged.
- **AC-3** — Given a fill over REST whose `execId`, `lastMkt` or `execRefId` is over its limit, when
  it is posted, then the answer is `400` naming that field.
- **AC-4** — Given a client's create over Kafka with an over-long `text`, when it is
  consumed, then it is refused on the first attempt, a REFUSED command-log row names the field,
  the record is acknowledged, and the next record of the partition is consumed within 5 seconds.
- **AC-5** — Given a fill over Kafka with an over-long `execId`, when it is consumed, then it is
  not retried and is on the dead-letter topic within 5 seconds, as a refused venue fact.
- **AC-6** — Given the command API contract, when its command schemas are checked, then every
  string property has a `maxLength`.
- **AC-7** — Given the entities a command is stored in, when the drift test runs, then every
  command string that is stored has a limit no greater than its column's length. A column
  shortened without its limit fails the test.
- **AC-8** — Given a command over Kafka that passes validation and still raises a database data
  exception (SQLState class 22), when it is consumed, then it is dead-lettered on its first
  failure and not retried.
- **AC-9** — Given a database error that is retried today (a lock timeout, a lost connection),
  when it is classified, then it is still retried.
- **AC-10** — Given the Kafka command and the REST command with the same over-long value, when
  both are refused, then both name the same field and the same limit.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-contracts, oms-core, oms-kafka-errors, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | `oms-cmd-api.yml` and the shared schemas: `maxLength` on every command string. Not breaking: each limit is the column's length, so every value that can be stored today is still accepted. Avro: none |
| Data (tables, migrations) | None |
| Events / Kafka topics | None. A record with an over-long string reaches the dead-letter topic sooner, or is acknowledged as refused |
| Consumers (oms-ui, downstream) | Clients get `400` instead of `500` for an over-long string. oms-ui's forms may take the limits from the contract later; not in this ticket. A change to oms-contracts and oms-kafka-errors also verifies every service that consumes them |
| Knowledge base | `domain/interfaces/command-api.md`, `framework/validation-engine.md`, `architecture/patterns/kafka-messaging.md` (error policy table), `log.md` |

## Open Questions

- [resolved] Is a database data exception dead-lettered at once? → yes. A value the database
  refuses for its form is refused again on every retry. Retrying it only holds the partition.
- [resolved] Is an over-long venue fact acknowledged, as the Goal says for Kafka, or kept? → kept
  as a dead letter at once. SPEC-0135 decided that a refused fact of the venue is never dropped,
  and that decision is newer than the review finding. A client's request is acknowledged as
  refused.
- [resolved] Where do the limits come from on the Kafka path? → the command API contract. A Kafka
  command is converted to the command API's model before it is dispatched, so the same limits can
  be checked there.
- [resolved] Which limit when two columns store the same value? → the shorter one.
- [deferred] Should the limits be tighter than the columns (a `clOrdId` of 64, as in FIX
  practice)? → That would refuse values accepted today and is a breaking change for its own
  ticket.
- [resolved] Which fields do AC-3 and AC-4 use? → fields the commands have. A fill has no `text`
  and a cancel request carries only ids, so AC-3 names `execRefId` and AC-4 uses a create, whose
  order has a `text`. Found while designing, 2026-12-19.
