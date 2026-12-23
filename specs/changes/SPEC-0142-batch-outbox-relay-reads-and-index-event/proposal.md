# Proposal — SPEC-0142: Batch outbox relay reads and index event versions

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The cost of publishing one message grows with the number of events of its order, and the relay
works one row at a time. This is finding R-19 of the
[architecture review](../../../oms-knowledge-base/architecture/assessments/architecture-review-2026-12-16.md).
The relay is the first throughput ceiling expected at the target load of 1,000 executions per
second.

- **The snapshot lookup reads every event of the order.** `OutboxPayloads` runs
  `findByOrderIdAndVersion` for each pointer row. Since changelog 017 moved the unique keys to
  `order_event_keys`, `order_events` has only `idx_order_events_order_id`, on `order_id` alone. The
  lookup uses it in every monthly partition and filters on the version. For an order with hundreds
  of fills, each published message costs hundreds of row reads. `OrderReplayService` uses the same
  access path.
- **One query per row.** The relay runs one snapshot query per pointer row and one
  `findByOrderIdAndExecId` per execution row.
- **One delete per row.** `OutboxRelay` deletes each acknowledged row with its own statement.
- **The batch is small.** `OUTBOX_BATCH_SIZE` defaults to 100, which at three messages per fill is
  about 33 fills per batch.

If nothing is done, a client order worked in many slices slows the relay for every order, and the
outbox dwell that SPEC-0139 made visible grows with load.

## What Changes

- **`order_events` gets an index on `(order_id, version)`.** `idx_order_events_order_id` is
  dropped: the new index serves the queries by `order_id` alone as well. A new Liquibase changelog
  does both, for the existing partitions and for partitions created later.
- **The relay reads a batch's snapshots in one query** and its executions in one query.
- **The relay deletes a batch's acknowledged rows in one statement.**
- **`OUTBOX_BATCH_SIZE` gets a higher default**, the value the measurement below supports. The
  environment variable still overrides it.
- **The relay's throughput is measured before and after**, on the same host and load shape, and
  recorded in a dated assessment in the knowledge base.
- Unchanged: what is published, the order of a key's messages, the handling of failed and parked
  rows, leadership.

## Scope

### In scope

- The index change on `order_events`.
- Batched reads and the batched delete in the outbox relay.
- The new default of `OUTBOX_BATCH_SIZE`.
- The before and after measurement, and the knowledge-base pages on the outbox and the event log.

### Out of scope

- **More than one relay, or publishing in parallel per key.** The relay stays one drain at a time
  per instance.
- **The other write costs of an event** (R-21): the three serializations, the indexes of
  `order_events`, `saveAndFlush`. SPEC-0144 measures them first.
- **The load run shaped like the target** (SPEC-0144).
- **Other indexes of `order_events`.** Only `idx_order_events_order_id` is replaced.
- **The retention and archive jobs.**

## Acceptance Criteria

- **AC-1** — Given the migrated schema with events in more than one monthly partition, when the
  lookup of one event by `order_id` and `version` is explained, then every partition scan has an
  index condition on both columns, and no index named `idx_order_events_order_id` exists.
- **AC-2** — Given the migrated schema, when the events of one order are read in version order,
  as replay does, then the plan uses the new index and has no sort step and no sequential scan.
- **AC-3** — Given a partition that partition maintenance creates after the migration, when its
  indexes are listed, then it has the `(order_id, version)` index.
- **AC-4** — Given a pending batch of 50 pointer rows and 50 execution rows, when the relay drains
  it, then exactly one statement reads `order_events`, one reads the executions and one deletes
  outbox rows. A batch of 5 and 5 runs the same three statements.
- **AC-5** — Given an order with 300 events and one pending pointer row, when the relay publishes
  it, then the published message is the snapshot of that row's version, and the statement count is
  the same as for an order with one event.
- **AC-6** — Given a batch in which one send fails and the others are acknowledged, when the drain
  ends, then the acknowledged rows are gone, and the failed row is still there with its attempt
  count raised by one and its error recorded, as today.
- **AC-7** — Given two pending rows of one key with versions 4 and 5, and rows of other keys in the
  same batch, when the relay drains, then version 4 is sent before version 5.
- **AC-8** — Given a pointer row whose event is missing, when the batch is drained, then that row
  is handled as today (it fails and is retried or parked) and every other row of the batch is
  published.
- **AC-9** — Given a backlog of at least 20,000 outbox rows of orders with at least three fills
  each, built while the relay is paused and then drained, before and after this change on the same
  host with the same harness, when the assessment is written, then it states the relay's published
  messages per second for both runs and the batch size of each, and the rate after is not lower
  than before.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-core, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | None |
| Data (tables, migrations) | One new Liquibase changelog (next free number): create the index on `order_events (order_id, version)`, drop `idx_order_events_order_id`. No column changes |
| Events / Kafka topics | None. The same messages in the same order per key |
| Consumers (oms-ui, downstream) | None |
| Knowledge base | `domain/model/` pages on the outbox and the event log, `infrastructure/observability.md` if the batch size is named, a dated assessment with the measurement, `log.md` (R-19 closed) |

## Open Questions

- [resolved] Which batch size? → assumption: measure 100, 250 and 500 and take the best as the new
  default. The assessment records all three.
- [resolved] Can the index be built without blocking writes? → not with a plain changelog.
  PostgreSQL cannot build an index concurrently on a partitioned table in one statement; it takes
  a build per partition outside a transaction, which a Liquibase changelog can only do through
  custom Java code. The changelog therefore builds the index in the ordinary way, which blocks
  writes to `order_events` for the length of the build, as changelog 017 did when it partitioned
  the table. That is accepted while the system has no production deployment; a migration without
  the block is a follow-up for the first rolling upgrade. The design states the expected build
  time.
- [resolved] Why is the measurement not a load-suite run? (Changed on reopening, 2026-12-19.) →
  The load suite runs against the compose stack, where a backlog cannot be built: fills exist only
  once the relay has published their orders. The measurement uses a harness that pauses the relay,
  builds the backlog and times the drain.
- [deferred] Does the batched delete change the lock order against a second relay instance? → The
  rows are already claimed `FOR UPDATE` by the draining transaction, so the delete takes no new
  lock. The design confirms it.
