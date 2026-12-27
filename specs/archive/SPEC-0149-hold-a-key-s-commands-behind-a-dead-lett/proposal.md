# Proposal — SPEC-0149: Hold a key's commands behind a dead letter

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

When a command is dead-lettered, the later commands of the same order tree are applied without it.
These are findings R-7 and R-8 of the
[architecture review](../../../oms-knowledge-base/architecture/assessments/architecture-review-2026-12-16.md).

- **The outbox holds a key behind a parked row. The command consumer does not.** When
  `commandErrorHandler` dead-letters a record, the partition moves on to the next record.
- **The next commands change the order without it.** Example: a fill is dead-lettered for a fault.
  The venue's cancel confirmation that follows is valid on its own and is applied. The order is
  now cancelled, and the redriven fill is refused because the order is not LIVE. The operator
  cannot restore what the venue reported.
- **SPEC-0135 covers part of this.** A venue fact the rules refuse is now kept as a dead letter,
  so the fills after a dead-lettered accept are kept too, in offset order. A later command that is
  valid on its own is still applied out of sequence.
- **A late send can arrive out of order** (R-8). If relay leadership moves while a send is still
  in flight, a consumer can see version 4, then 5, then 4 again. The Kafka contract does not say
  what a consumer does with the late one.

The Goal asks the proposal to choose between a runbook step and a table of held keys. This
proposal chooses the table, and includes the runbook step. The reason is the example above: only a
hold makes a redrive in offset order restore the sequence. See Open Questions.

If nothing is done, a single dead letter can leave an order in a state that no redrive can
correct.

## What Changes

- **A dead-lettered command holds its key.** When a command record is dead-lettered, its root
  order id (the record's key) is written to a table of held keys, with the record's topic,
  partition and offset.
- **A command for a held key is not applied.**
  - From Kafka it is sent to the dead-letter topic too, marked as held, and acknowledged. So the
    key's commands lie in the dead-letter topic in their original order.
  - Over REST it is answered `409` with a problem type of its own, and nothing is applied.
  - The end-of-day and expiry jobs skip an order of a held key and count it as skipped.
- **Commands of other keys are not affected.**
- **Redriving the key's dead letters in offset order applies them in their original order.** The
  key is released when the last of its dead letters has been redriven. A command that arrives
  before that is held as well.
- **Held keys are visible**: a gauge with their number, on the pipeline dashboard, and the
  runbook of `oms-dead-letters` says how to list a key's held commands and redrive them.
- **The Kafka contract states the consumer rule**: for an order, a consumer ignores a message
  whose version is at or below the last one it applied.
- **The streaming service follows that rule** and has a test for it.

## Scope

### In scope

- The table of held keys, written by the command consumer's dead-letter path and cleared by the
  redrive.
- Holding Kafka commands, REST commands and the scheduler's commands of a held key.
- The gauge, the dashboard panel and the runbook step.
- The consumer rule in the Kafka contract, and the streaming service's handling and test.

### Out of scope

- **Redriving a key's dead letters with one call.** The operator redrives them one by one, in
  offset order, with the existing redrive endpoint.
- **Releasing a key without redriving** (dropping a dead letter for good). An operator who decides
  that does it in the database; a command for it is its own ticket.
- **The outbox's own hold behind a parked row.** It exists.
- **The simulator's consumer.** Its answers have stable command ids, so a late message produces a
  repeat that oms-core recognises (SPEC-0151 completes that for the accept).
- **A new alert rule.** `oms-dead-letters` fires for the first dead letter of the key.

## Acceptance Criteria

- **AC-1** — Given a command over Kafka that is dead-lettered for a fault, when the error handler
  has routed it, then the table of held keys has one row for the record's key with its topic,
  partition and offset, and the held-keys gauge is 1.
- **AC-2** — Given a held key, when a later command for the same key arrives that would be valid
  on its own, then it is not applied, the order has no new event, the record is on the dead-letter
  topic marked as held, and its offset is committed.
- **AC-3** — Given a held key, when commands for another key arrive on the same partition, then
  they are applied as usual.
- **AC-4** — Given a key held behind a dead-lettered fill, with the venue's cancel confirmation
  held after it, when an operator redrives both in offset order, then the fill is applied before
  the cancel, the order's quantities include the fill, and the key is no longer held.
- **AC-5** — Given a key with two dead letters, when only the first has been redriven and a new
  command for the key arrives, then the new command is held too.
- **AC-6** — Given a held key, when a command for it is posted over REST, then the answer is `409`
  with the held-key problem type, and nothing is applied.
- **AC-7** — Given an order of a held key that is due to expire, when the expiry job runs, then
  the order is skipped and counted as skipped. After the key is released, the next run expires it.
- **AC-8** — Given two oms-core instances, when one dead-letters a command, then a later command
  of that key consumed by the other instance is held.
- **AC-9** — Given a dead-lettered record that is redelivered because its offset was not
  committed, when it is dead-lettered again, then the key has still one hold for that record.
- **AC-10** — Given a redelivered duplicate of an applied command, or a command that is retried
  for a concurrency failure, when it is handled, then no key is held.
- **AC-11** — Given order messages of one order with versions 4, 5 and then 4 again, when the
  streaming service consumes them, then its subscribers receive versions 4 and 5 once each.
- **AC-12** — Given the Kafka contract page, when it is read, then it states the rule that a
  consumer ignores a version at or below the last one it applied for an order, and the runbook of
  `oms-dead-letters` has the step for a held key.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-contracts, oms-core, oms-streaming-service, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | `oms-cmd-api.yml` documents a new `409` problem type for a held key (additive; the description of the `409` answer). Avro: none |
| Data (tables, migrations) | One new Liquibase changelog (next free number): the table of held keys |
| Events / Kafka topics | The command dead-letter topic also receives held commands, marked by a header. No new topic |
| Consumers (oms-ui, downstream) | oms-ui shows the `409` like other refusals. The streaming service drops late versions. The pipeline dashboard gets a panel |
| Knowledge base | `architecture/patterns/kafka-messaging.md` (consumer rule, hold), `infrastructure/observability.md` (runbook, metric), the redrive documentation, `log.md` (R-7 and R-8 closed) |

## Open Questions

- [resolved] The runbook step alone, or the table of held keys? → the table, with the runbook
  step. The runbook can tell an operator which later commands were applied out of sequence, but
  not undo them: a cancel applied ahead of a dead-lettered fill leaves an order no redrive can
  correct. The outbox already holds a key behind a parked row, and since SPEC-0135 refused venue
  facts are kept as dead letters, so half the mechanism exists. The cost is that an order tree
  stops until an operator acts, which is the same cost the outbox hold already has, and the
  dead-letter alert already calls the operator.
- [resolved] Which dead letters hold a key? → every command record the error handler dead-letters,
  refused venue facts included. A record that cannot be decoded holds by its record key.
- [resolved] Should a held REST command be queued? → no. REST has no queue to keep it in order.
  It is refused with `409`, and the caller retries after the release.
- [resolved] Does the streaming service drop a late version, or reorder? → it drops it. The
  message it would carry is older than what the subscriber already has.
- [deferred] A key held for a long time blocks its tree. → The held-keys gauge and the dead-letter
  alert show it. An alert on the age of a hold is added if operations ask for it.
