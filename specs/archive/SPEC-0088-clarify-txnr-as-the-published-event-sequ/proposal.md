# Proposal — SPEC-0088: Clarify txNr as the published event sequence

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The Goal asks whether published entity events carry the sequence number of the transaction that
changed the object, and whether some mechanism already does this. **One already does.** Since
SPEC-0027, `Order.txNr` is the version of the order's latest event in `order_events`.
`OrderEventAppender` takes `txNr + 1` for every change, writes it as `order_events.version` in the
same transaction and stages the outbox row with it as `aggregate_version`. `OutboxRelay` then
publishes it:

- as `eventId` on `OrderMessage` (`oms_orders`);
- as `orderVersion` on `Execution` (`oms_executions`) and `OrderExecution`
  (`oms_order_executions`).

The unique `(order_id, version)` on the event log makes it the optimistic lock. SPEC-0050 built
`expectedVersion` on commands on top of it, and the query API returns it as `eventVersion`.

The number is used correctly, but it is hard to tell from the outside that it is one per-order
transaction sequence:

- **Four names for one number:** `txNr` on the entity and in the query API, `aggregateVersion` in
  the outbox, `eventId` / `orderVersion` on Kafka, and `eventVersion` in the APIs.
- **Undocumented contract fields:**
  - `OrderMessage.eventId` has no `doc`, and its nullable type suggests it can be absent.
  - The query API's `txNr` has no description and duplicates `eventVersion`.
  - The UI labels it "Transaction Number".
- **Stale text:**
  - `CLAUDE.md` and `architecture/concepts/state-store.md` still describe `txNr` only as an
    optimistic-locking field.
  - A streaming-service comment calls `eventId` a "database event ID".
- **Untested guarantees:** no test pins down the properties a consumer relies on:
  - the sequence starts at 1 and rises by exactly 1 per published change;
  - a refused command or a lost race leaves no gap and no duplicate;
  - an execution message carries the same number as the order message of the same change.

If we do nothing, consumers (the streaming service, booking (planned), the exchange simulator)
keep inferring the semantics from code. A future change could also break the sequence without a
failing test, for example a write path that publishes without appending an event, or one that
appends twice per transaction.

## What Changes

- **Contracts (doc only, no type change):**
  - `OrderMessage.eventId` gets a `doc`: the order's per-order transaction sequence, which equals
    `order_events.version` and the order's `txNr`, starts at 1 and rises by 1 per change.
  - The `doc` of `orderVersion` on `Execution` and `OrderExecution` names the same sequence.
  - The query API's `OrderDto.txNr` gets a description saying it equals `eventVersion` (0 before
    the first event, where `eventVersion` is absent).
- **Tests** pin down the sequence guarantees end to end (the ACs below).
- **Docs:**
  - `CLAUDE.md`, `architecture/concepts/state-store.md` and the glossary describe `txNr` as the
    order's transaction sequence, published as `eventId` / `orderVersion`.
  - The glossary maps all four names to it.
  - The misleading streaming-service comment is corrected.
- No behaviour change is intended. If a test exposes a write path that breaks the sequence, fixing
  it is in scope.

## Scope

### In scope

- Avro `doc` and OpenAPI `description` text for the fields above.
- Integration tests in oms-core for the sequence guarantees: the happy path, a refusal, a
  concurrent conflict, and a bust.
- Fixes to any write path those tests show to break the guarantees.
- Knowledge-base, `CLAUDE.md` and code-comment updates.

### Out of scope

- Renaming `txNr`, `eventId`, `orderVersion` or `eventVersion` in any contract, column or class.
  That is a breaking contract change; it is deferred (see Open Questions).
- Making `OrderMessage.eventId` non-nullable. Removing `null` from the union is not BACKWARD
  compatible under P-04.
- Deprecating or removing the query API's `txNr`.
- A separate version sequence for executions. Execution changes (fill, bust, correction) are
  versioned by the order's sequence, through `orderVersion`.
- A global (cross-order) sequence or a Kafka offset-based ordering guarantee.
- The UI label "Transaction Number".

## Acceptance Criteria

- **AC-1** — Given a new order, when it is created, accepted, partially filled and then filled,
  then:
  - its `oms_orders` messages carry `eventId` 1, 2, 3, 4 in that order, with no gap and no
    duplicate;
  - each `eventId` equals the `order_events.version` of that change;
  - the last one equals the order row's `txNr`.
- **AC-2** — Given the fills in AC-1, when they are published, then each `oms_executions` and
  `oms_order_executions` message's `orderVersion` equals the `eventId` of the `oms_orders` message
  for the same change (3 and 4).
- **AC-3** — Given an order at version n, when a command is refused (an `expectedVersion` other
  than n, or an illegal state transition), then:
  - no `order_events` row is appended;
  - `txNr` stays n;
  - no outbox row or Kafka message is produced for that order;
  - its next accepted change is published with `eventId` n + 1.
- **AC-4** — Given two fills applied concurrently to the same order at version n, when both
  commit, then:
  - the order's events and published messages carry versions n + 1 and n + 2, exactly once each;
  - the final `txNr` is n + 2.

  A retried loser counts as a later change; no version is published twice.
- **AC-5** — Given a filled order, when one of its fills is busted, then the bust's `oms_orders`
  message and `oms_executions` message carry the next version (`eventId` = `orderVersion` =
  previous `txNr` + 1).
- **AC-6** — Given an order with at least one event, when it is read through the query API
  (`GET /api/query/orders/{orderId}`), then its `txNr` equals its `eventVersion`.
- **AC-7** — Given the contracts, when `cd oms-contracts && ./gradlew check` runs, then:
  - it passes, including the schema-compatibility tests against the `compat/` baselines (the Avro
    change is doc-only);
  - `OrderMessage.eventId`, `Execution.orderVersion` and `OrderExecution.orderVersion` each have a
    `doc` naming `order_events.version`;
  - the query API's `OrderDto.txNr` has a non-empty description.
- **AC-8** — Given the knowledge base, when
  `node tools/okf-check/okf-check.mjs oms-knowledge-base` runs, then:
  - it reports no errors;
  - the glossary row for `txNr` names `eventId`, `orderVersion`, `eventVersion` and
    `aggregateVersion`;
  - neither `CLAUDE.md` nor `architecture/concepts/state-store.md` describes `txNr` only as
    optimistic locking.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-contracts (doc text), oms-core (tests; fixes only if a test fails), oms-streaming-service (one comment) |
| Contracts (OpenAPI / Avro) | Doc and description text only, on `OrderMessage.eventId`, `Execution.orderVersion`, `OrderExecution.orderVersion` and the query API's `OrderDto.txNr`. No type or field change; BACKWARD compatible |
| Data (tables, migrations) | None |
| Events / Kafka topics | None in shape. The guarantees on `oms_orders`, `oms_executions` and `oms_order_executions` become tested |
| Consumers (oms-ui, downstream) | None. They can rely on the documented sequence |
| Knowledge base | `domain/model/glossary.md`, `architecture/concepts/state-store.md`, `domain/interfaces/message-api.md` (field semantics), `domain/model/order.md` (cross-check); also `CLAUDE.md` |

## Open Questions

- [resolved] Does an existing mechanism already carry the transaction's sequence number on
  published events? → Yes: `txNr` = `order_events.version` = `eventId` / `orderVersion`
  (SPEC-0027). This ticket documents it and pins it down with tests instead of adding a new
  mechanism.
- [resolved] Should executions have their own sequence? → assumption: no. Every execution change
  (fill, bust, correction) is an order event, and `orderVersion` already identifies it. A
  per-execution counter would be a second, redundant sequence.
- [deferred] Rename the four field names to one (e.g. `version`) and deprecate the query API's
  `txNr`. → Safe to defer: it is cosmetic and breaking (P-04). If wanted, a later ticket can do it
  together with a UI label change.
- [deferred] Make `OrderMessage.eventId` non-nullable. → Safe to defer: the producer always sets
  it, AC-1 tests that, and tightening the union needs a compatibility migration.
