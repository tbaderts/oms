# Proposal — SPEC-0205: Detect repeated ids that carry different content

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

oms-core recognises a repeat by its id alone and acknowledges it. That is right when the venue or Kafka sends the same
message twice. It is wrong when the id is the same and the content is not:

- **A fill that reuses an `execId`** with another quantity or price is acknowledged as already applied
  (`DeduplicateExecutionTask`). The OMS and the venue then disagree about the order, and nobody is told. `idempotence.md`
  lists this as a known gap.
- **A new fill that reuses a `commandId`** of the same order is acknowledged as a duplicate (`DeduplicateCommandTask`),
  although its `execId` is new. A real trade is lost. `DuplicateCommandIntegrationTest` currently expects this over REST.

Both leave one INFO line and a `REFUSED` row that look like a harmless repeat. Every other venue fact that the OMS cannot
apply is kept on the dead-letter topic for an operator (SPEC-0135). These should be too. The behaviour was read in the
code; the consequences were not tested.

## What Changes

- A true repeat is handled as today: acknowledged on Kafka, 409 `duplicate-command` over REST.
- A conflicting repeat of a venue fact over Kafka is dead-lettered at once as a refused venue fact. Its order is held
  and the existing alert `oms-venue-fact-refused` fires.
- A conflicting repeat over REST is answered 409 with a problem type of its own, so that a sender does not mistake it
  for "already applied".
- A conflicting repeat of a request (for example a cancel request) over Kafka is refused and acknowledged, as every
  refused request is, with a reason that says that the content differs.

## Scope

### In scope

- Fills: the same `execId`, or the same `commandId`, with different content.
- All other commands that carry a `commandId`: the same id with another type or other business fields.
- A failing test for each of the two fill cases before the fix.

### Out of scope

- Applying the conflicting message, or correcting the first one. An operator decides; the venue has bust and correct.
- Creates: a repeated `(sessionId, clOrdId)` stays a duplicate whatever else it says.
- Ids of archived orders.
- A new metric or alert: the existing ones cover a refused venue fact.
- Making the simulator repeat identical fills after a crash (see Open Questions).

## Acceptance Criteria

- **AC-1** — Given an applied fill, when a fill with the same `execId` and another `lastQty` or `lastPx` arrives over Kafka with a new `commandId`, then it is dead-lettered on the first attempt as a refused venue fact, with a reason that names the `execId` and both values, and its order tree is held.
- **AC-2** — Given an applied fill, when a fill with the same `commandId` and a new `execId` arrives over Kafka, then it is dead-lettered and its tree held as in AC-1, with a reason that names the `commandId`.
- **AC-3** — Given an applied fill, when the same fill arrives again over Kafka, with the same or a new `commandId` and with the numbers written at another scale (100 and 100.00), then it is acknowledged, with no dead letter, no hold and no second execution.
- **AC-4** — Given an applied fill that was busted or corrected since, when the original fill arrives again, then it is acknowledged as a repeat.
- **AC-5** — Given an applied command other than a fill, when its `commandId` arrives again over Kafka with another type or other business fields, then a venue fact is dead-lettered as in AC-1, and a request is refused and acknowledged, with a reason that says the content differs.
- **AC-6** — Given an applied command, when it arrives again and differs only in `sentAt`, `correlationId`, `causationId`, `producer` or `expectedOrderVersion`, then it is acknowledged as a repeat.
- **AC-7** — Given the conflicts of AC-1, AC-2 and AC-5, when they are sent over REST, then each is answered 409 with the problem type `urn:oms:error:conflicting-repeat`, the `orderId` and the repeated id, while a true repeat still gets `urn:oms:error:duplicate-command`.
- **AC-8** — Given any conflicting repeat, when it has been handled, then the order, its executions, its events and the outbox are unchanged, and the command log has a `REFUSED` row with the reason.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-core, oms-contracts, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | OpenAPI, additive: the problem type `conflicting-repeat` in the description of the 409. Avro: none |
| Data (tables, migrations) | None expected: the execution and the stored command of the event hold what is compared |
| Events / Kafka topics | None in shape. Conflicting repeats now appear on `commands.oms-core.DLT` |
| Consumers (oms-ui, downstream) | A venue that sends over REST sees the new problem type for a conflict. The simulator can cause conflicts after a crash (see Open Questions) |
| Knowledge base | `architecture/concepts/idempotence.md` (the known gap goes), FR-010, `architecture/patterns/kafka-messaging.md`, `domain/interfaces/command-api.md`, `infrastructure/observability.md` (runbook of a refused venue fact), `log.md` |

## Open Questions

- [resolved] Which fields of a fill are compared? → assumption: `lastQty` and `lastPx` for the same `execId`, and also the
  `execId` for the same `commandId`. Those decide quantity and money. Times and texts may differ when a venue resends.
- [resolved] The goal says to dead-letter a mismatch. Does that include requests? → assumption: no, only venue facts. A
  request is refused with its reason, because its sender can make it again, and a dead letter would hold the whole order
  for a sender's mistake.
- [resolved] What if the stored command can no longer be read (TD-31)? → assumption: it counts as a repeat, as today, with
  a WARN line. A fill is compared with its execution, so it is not affected.
- [deferred] The simulator derives an `execId` from the order, but may plan other quantities or prices when it gets the
  order again after a crash. Such a fill is dropped quietly today and will be dead-lettered. → Safe to defer: it needs a
  crash before the offset is committed, and the alert then shows a real difference between the venue and the OMS.
