# Proposal — SPEC-0204: Handle reused order ids and registry outages correctly

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

Two failures on the command path are put in the wrong class. Both were read in the code and not tested.

**A reused order id is retried without end (TD-35, high).** A create may carry its own `orderId`. Nothing checks that
it is new, and `orders.order_id` has no unique key. The clash shows only when the first event is written: version 1 of
that order exists already, which is reported as a concurrency failure. On Kafka a concurrency failure is retried for as
long as it takes, so this record blocks its partition and every order on it. Over REST the sender gets a 409 that says
"retry the command", which can never succeed. If the id belongs to an archived order, the primary has no rows left and
accepts the create. Its event then clashes with the old one on the archive replica, which stops replication and with it
archiving.

**A registry outage dead-letters valid commands (TD-36).** When the schema registry cannot be reached and the schema is
not cached yet, `CommandDecoder` wraps the failure in `UndecodableCommandException`, which is never retried. After a
restart during a short outage, each valid command goes to the dead-letter topic at once and holds its order tree until
an operator redrives it. The shared `ErrorClassifier` already treats such a failure as retryable, but never gets to
decide.

One bad create is enough to stop a partition. oms-ui and Mission Control do not send an `orderId` on a create, so the
risk is with other senders.

## What Changes

- A create with an `orderId` that was used before is refused for good: on Kafka it is acknowledged and logged as
  `REFUSED`, over REST it is answered 400 with the reason. Until now it was a retry without end, or a retryable 409.
- The same holds when the id belongs to an order that was archived.
- A command that cannot be decoded because the schema registry is unavailable is retried within the error policy's
  window (`kafka.error-policy.retry-for`, two minutes by default). It is dead-lettered only after that.

## Scope

### In scope

- The check of a create's `orderId` against current and archived orders.
- The classification of decode failures in oms-core's command listener.
- A failing test for each defect before its fix.

### Out of scope

- Removing `orderId` from creates.
- Keeping `(sessionId, clOrdId)` reserved after archiving. Its reuse stays allowed, as documented in `idempotence.md`.
- The answer to a duplicate `clOrdId`, and the content of repeated commands (SPEC-0205).
- A registry outage longer than the retry window: commands are then dead-lettered, as for any other outage.
- Any other failure that is retried as a concurrency failure.

## Acceptance Criteria

- **AC-1** — Given an existing order, when a create with the same `orderId` and a new `clOrdId` arrives over Kafka, then it is acknowledged without a retry or a dead letter, the command log has a `REFUSED` row that names the `orderId`, and the next command on the same partition is applied.
- **AC-2** — Given an existing order, when the same create arrives over REST, then the answer is 400 with a reason that names the `orderId`, not a retryable 409.
- **AC-3** — Given a refused create of AC-1 or AC-2, when the database is read, then the existing order, its events and the outbox are unchanged and no second order exists.
- **AC-4** — Given an order that has been archived, when a create with its `orderId` arrives while the archive replica is unreachable, then the create is refused as in AC-1, and after the replica is back replication goes on and a later closed order is archived.
- **AC-5** — Given two creates with the same new `orderId` and different `clOrdId`s, when they are processed at the same time, then exactly one order exists and the other create is refused for good after at most one retry.
- **AC-6** — Given a create with an unused `orderId`, or with none, when it is processed, then the order is created as today, with the given id or a generated one.
- **AC-7** — Given a schema that is not cached, when a valid command arrives while the schema registry refuses connections or answers 503, and the registry returns within the retry window, then the command is applied once, with no dead letter and no held order.
- **AC-8** — Given the registry stays unavailable for longer than the retry window, when the window ends, then the command is dead-lettered with its original bytes.
- **AC-9** — Given a reachable registry, when a record is not Avro or names an unknown schema id, then it is dead-lettered on the first attempt, as today.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-core, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | No change of shape. The refusal is the 400 that a refused create has today |
| Data (tables, migrations) | Likely a new changelog, because the primary must know the ids of archived orders and guard against concurrent creates. The design decides how |
| Events / Kafka topics | None in shape. Fewer dead letters during a registry outage; the partition waits for up to the retry window instead |
| Consumers (oms-ui, downstream) | None. A sender that reuses an `orderId` gets a final 400 instead of a retryable 409 |
| Knowledge base | `architecture/concepts/idempotence.md`, `architecture/patterns/kafka-messaging.md`, `architecture/concepts/retention-and-archive.md`, `domain/interfaces/command-api.md`, a requirement for the order id next to FR-004, `technical-debt-register.md` (TD-35 and TD-36 go), `log.md` |

## Open Questions

- [resolved] Refuse only used ids, or stop accepting an `orderId` on a create at all? → assumption: refuse used ids, as
  the goal says. Refusing every sender-chosen id would be simpler and would cover archived orders without a lookup, but
  it takes away something the contract offers. Say so at the approval if you prefer it.
- [resolved] Which creates count as used when the order is the sender's own, resent unchanged? → It is a duplicate either
  way. The reason may name the `clOrdId`, as today.
- [resolved] Must ids of orders archived before this ticket be known? → assumption: no. The databases were reset, orders
  are archived 30 days after they close, and the OMS is a development environment.
