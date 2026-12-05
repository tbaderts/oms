# Proposal — SPEC-0111: Add the first event snapshot upcaster

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

Every `order_events` row keeps a JSON snapshot of the order (`order_snapshot`) and the causing command
(`transaction`). `Order` ignores unknown properties. So if an `Order` field is renamed, or its type
changes, older snapshots lose that value without any error, or fail to decode. The ticket Goal is to
write and test the first upcaster, so that such a change can be made without breaking the reading of
older events (review 2026-12-04, finding C-5).

SPEC-0024 laid the groundwork, but it stopped short
([State store, "Event schema versions and upcasting"](../../../oms-knowledge-base/architecture/concepts/state-store.md)):
- Every row carries `schema_version`. Rows from before that column are treated as version 1.
  `OrderEventSchemaVersion.CURRENT` is 1.
- The upcasting rule lives only in `StoredEventDecoder`, in **test** scope. Only the golden-fixture
  test and the replay harness use it.
- No upcast step exists. The rule's "one step per version" chain has never been exercised.
- The page itself says: "Production readers do not apply it yet … before the first bump, the
  production read paths must decode through the same rule."

The production readers decode the snapshot straight into `Order` through Hibernate:
- `OrderReplayService.replay`/`replayAt` (used by `EventLogReconciler`);
- `OrderEventReadService`, which serves the query API `GET /orders/{orderId}/events`;
- `ProjectionRebuilder`;
- `OutboxPayloads.snapshotOf`, for outbox rows staged without a payload.

There is already one snapshot whose meaning has changed. Before SPEC-0027, a snapshot's `txNr` was an
older counter, not the event version. `OrderReplayService.replayAt` patches this ad hoc
(`toBuilder().txNr(event.getVersion())`). The other readers don't, so for those old rows
`GET /orders/{orderId}/events` returns a `txNr` that differs from the event's `version`.

If nothing is done, the first change to an `Order` field that isn't purely additive will quietly
corrupt history in replay, reconciliation, projection rebuilds and the event-history API. The upcast
path will also stay untested until the day it is urgently needed. Who is affected: operations and
support, who read event history and reconciliation results; downstream consumers of re-published
legacy outbox rows; and every later ticket that changes the shape of `Order`.

## What Changes

- **Production readers decode snapshots through the upcasting rule.** Replay, the query API
  event history, projection rebuild and outbox payload resolution all read `order_snapshot` through
  one production decoder. It applies the upcast steps from the row's effective version up to
  `CURRENT` before the JSON becomes an `Order`. The test-scope `StoredEventDecoder` (golden fixtures,
  replay harness) uses the same production rule, so there is no second copy.
- **A chain of upcast steps.** Each step is a pure JSON transformation from version *n* to *n+1*.
  They are registered in one place and applied in order. A chain with a missing step is refused
  when the chain is built, not when a row is read.
- **The first step, v1 → v2: the snapshot's `txNr` is the event version.** The step sets
  `order_snapshot.txNr` to the row's `version`. This is the SPEC-0027 meaning of `txNr`, and the
  step is idempotent on rows that already comply. The ad hoc patch in `OrderReplayService` goes away.
  - Visible change: for pre-SPEC-0027 rows, `GET /orders/{orderId}/events` now returns
    `orderSnapshot.txNr` equal to the event's `version`, as replay already does. It is a correction
    and needs no contract change.
- **`OrderEventSchemaVersion.CURRENT` becomes 2.** New events are stamped `schema_version = 2`. Their
  snapshot already carries `txNr = version`, so the v1 → v2 step does nothing to them.
- **A newer version is refused in production too.** A row whose `schema_version` is newer than the
  build knows fails the read with an error naming both versions. It is never decoded partially.
- **Stored rows are never rewritten.** The log stays append-only. Upcasting happens on read only,
  with no backfill.
- **A test proves a rename and a type change.** A test-only step renames an `Order` field and
  changes a value's JSON type. It shows that a legacy row decodes with the value under the new name
  and type. This is the recipe later tickets follow.
- **Knowledge base updated.** The upcasting section of `architecture/concepts/state-store.md`
  documents the v1 → v2 step, the production readers, the refusal behaviour and the "how to add a
  step" procedure. `delivery/testing.md` (golden fixtures) is updated to match.

No breaking change: no contract, column or topic changes. Rolling back to the previous build is
safe, because that build ignores `schema_version` and reads v2 rows as before.

## Scope

### In scope

- A production upcasting decoder for `order_events.order_snapshot`, with an ordered chain of
  version steps and the rules for an unknown version, a newer version and a missing step.
- Routing every production reader of `order_snapshot` through it: `OrderReplayService`,
  `OrderEventReadService` / the query API `/orders/{orderId}/events`, `ProjectionRebuilder` and
  `OutboxPayloads`.
- The first real step (v1 → v2, `txNr` := event version), bumping `CURRENT` to 2, and removing the ad
  hoc `txNr` patch in `OrderReplayService`.
- Golden fixtures:
  - keep the existing v1 fixtures;
  - add one v1 fixture with a pre-SPEC-0027 `txNr`;
  - add one v2 fixture.
  The test-scope `StoredEventDecoder` delegates to the production rule.
- A test that demonstrates a rename and a type change with a test-only step.
- Knowledge-base updates (state-store upcasting section, testing page).

### Out of scope

- **Upcast steps for the `transaction` (command) JSON.** The version number covers both columns, but
  v1 → v2 is the identity on commands. Command steps come when a command shape changes.
- **Rewriting or backfilling stored rows.** The log is append-only, and upcasting happens on read only.
- **Renaming or retyping a real `Order` field.** This ticket makes it possible but does not do one.
- **The Avro `OrderMessage` and the streaming service.** Kafka messages have their own
  schema-registry compatibility rules. oms-streaming-service does not read `order_events`.
- **Redriving outbox rows that fail because of a newer schema version.** That is SPEC-0099 (redrive
  parked outbox rows). This ticket only ensures such a read fails clearly.
- **Alerting on refused reads.** That is SPEC-0100.
- **Architecture tests that forbid reading `OrderEvent.orderSnapshot` outside the decoder.** That
  is a candidate rule for SPEC-0109. Since SPEC-0109 runs earlier in the planned order, this ticket
  may add the rule to the architecture-test suite SPEC-0109 creates, if one exists by then.
- **Snapshot shape changes from sibling tickets.** SPEC-0102, SPEC-0103, SPEC-0104 and SPEC-0097
  may add `Order` fields. Additive fields need no step. Any non-additive change those tickets make
  adds its own step under this mechanism.

## Acceptance Criteria

- **AC-1** — Given an `order_events` row with `schema_version` null and a stored snapshot whose `txNr`
  differs from the row's `version` (pre-SPEC-0027 shape), when its order's history is read through the
  query API `GET /orders/{orderId}/events`, then that entry's `orderSnapshot.txNr` equals the entry's
  `version`, and every other snapshot field equals the stored value.
- **AC-2** — Given the same legacy row as the order's latest event, when the order is replayed
  (`OrderReplayService.replay`) and when the projection is rebuilt from it (`ProjectionRebuilder`),
  then the replayed order's `txNr` equals the event `version`, and the rebuilt projection rows equal
  those built from the same history stored as v2.
- **AC-3** — Given an outbox row staged without a payload whose `order_events` row is stored as
  schema version 1 with a pre-SPEC-0027 `txNr`, when the outbox relay publishes it, then the published
  order message carries the event version as its `eventId`/`txNr`, not the stale stored counter.
- **AC-4** — Given oms-core after this change, when a new order is created and filled, then every
  `order_events` row it appends has `schema_version = 2`. Reading those rows through each reader in
  AC-1..AC-3 returns the snapshot exactly as stored.
- **AC-5** — Given any read in AC-1..AC-3 that upcasts a row, when the read completes, then the
  row's stored `order_snapshot` and `schema_version` in the database are byte-for-byte unchanged.
- **AC-6** — Given an `order_events` row whose `schema_version` is `CURRENT + 1`, when it is read
  through each reader in AC-1..AC-3, then all of these hold:
  - the read fails with an error that names the stored version and the build's `CURRENT`;
  - no `Order` decoded from that row is returned or published;
  - the query API answers with a 5xx problem response, not a 200 with a partial snapshot.
- **AC-7** — Given the upcast chain is configured with `CURRENT = n` and no step from some version
  *k < n* to *k+1*, when the chain is built (application context start or decoder construction), then
  it fails with an error that names the missing step.
- **AC-8** — Given each committed golden fixture (v1 without a version column, v1 with a
  pre-SPEC-0027 `txNr`, v2), and a test-only step that renames an `Order` field in the JSON and
  changes the JSON type of a value (string → number), when the fixture test decodes each fixture,
  then all of these hold:
  - every fixture decodes to the current model through the production decoder;
  - with the test-only step registered, the renamed value is present under its new name with the
    new type;
  - no value is lost.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-core (decoder, readers, `OrderEventSchemaVersion`, tests, fixtures); oms-knowledge-base (state-store, testing pages) |
| Contracts (OpenAPI / Avro) | None. `orderSnapshot` in `oms-query-api.yml` keeps its schema; only the `txNr` of pre-SPEC-0027 entries is corrected. |
| Data (tables, migrations) | No migration. `order_events.schema_version` (changelog 014) is reused; new rows get 2; no backfill. |
| Events / Kafka topics | None. Legacy outbox rows staged without a payload now publish the corrected `txNr` (AC-3). |
| Consumers (oms-ui, downstream) | Event history in oms-ui shows the corrected `txNr` for pre-SPEC-0027 entries. No other change. The read paths here are not on the command hot path, so there is no latency impact on order flow. |
| Knowledge base | `architecture/concepts/state-store.md` (upcasting section: v1 → v2 step, production readers, refusal, how to add a step), `delivery/testing.md` (golden fixtures), `domain/model/` event-log page if it describes `schema_version` |

## Open Questions

- [resolved] What change should the first upcast step carry? No `Order` rename is pending, and
  inventing one would change public contracts. → assumption: the step is the SPEC-0027 `txNr`
  normalisation (`txNr` := event version). It is a real, existing drift in v1 snapshots and is
  contract-neutral. A rename and a type change are proven with a test-only step (AC-8). **Reviewer:
  confirm at approval.** If you want the first step to be an actual field rename, the goal stays
  the same but the contract impact changes.
- [resolved] Should stored rows be backfilled to v2? → assumption: no. The log is append-only, and
  upcasting happens on read only, as SPEC-0024 decided.
- [resolved] Should the command (`transaction`) JSON be upcast too? → assumption: the mechanism
  covers both columns, but only snapshot steps exist. v1 → v2 is the identity on commands.
- [resolved] What does the query API return for a row of a newer version? → assumption: the
  existing error handling's 5xx problem response, with the versions in the message. The relay
  treats it as any other failed payload resolution under its existing policy (redrive is SPEC-0099).
  Cheap to change in design.
- [resolved] Is it safe to deploy with mixed builds or roll back? → The read-only `oms-query`
  service runs the same build. The previous build ignores `schema_version` and reads v2 rows
  unchanged, so a rollback is safe. A newer row seen by an older build of *this* version is refused
  by design (AC-6).
- [deferred] Should an architecture test forbid reading `OrderEvent.getOrderSnapshot()` outside the
  decoder? → This belongs with SPEC-0109's architecture tests. It is safe to defer, because AC-1..AC-3
  cover every current reader.
