# Verification — SPEC-0111: Add the first event snapshot upcaster

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

All tests below ran in the `spec verify` run of 2026-12-05 12:15Z (`./gradlew check`, 732 s,
`evidence/oms-core-1.log`). The reports in `oms-core/build/test-results/{test,integrationTest}` show
no failures, errors or skips.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | A legacy row with a pre-SPEC-0027 `txNr` reads over `GET /orders/{id}/events` with `txNr == version`, and every other field as stored | `SnapshotUpcastIntegrationTest#eventHistoryCorrectsALegacyTxNr`: version 2 is made legacy in the database (`schema_version` null, stored `txNr` 17, both checked by JDBC); the API entry has `txNr == version`, equals the entry read before the row was made legacy, and every other field equals the stored JSON. Unit tests: `TxNrIsEventVersionStepTest` (3 methods) | PASS |
| AC-2 | Replay and projection rebuild read a legacy latest row as its version | `SnapshotUpcastIntegrationTest#replayAndRebuildReadALegacyRowAsItsVersion`: every event made legacy; `replay(id).txNr` equals the latest version; the rebuild rows equal those from the v2 history. `OrderReplayServiceTest#replayAtDecodesThroughTheCodec`. The projection takes its version from the event row, not from the snapshot's `txNr`, so the rebuild-equality half proves that nothing else changes. `aNewerRowIsRefusedByEveryReader` proves that the rebuild goes through the codec | PASS |
| AC-3 | A legacy pointer row publishes the event version, not the stale counter | `PointerOutboxIntegrationTest#aLegacyPointerPublishesTheEventVersion`: `eventId == 1`; the whole published record equals the one built from the row as stored before it was made legacy; the stored row is unchanged. `OrderMessage` carries no `txNr`, and `eventId` comes from the outbox row's aggregate version, so this observable also held before. `aPointerToANewerRowFailsAndPublishesNothing` (AC-6) proves the relay decodes through the codec (design, "Changed during implementation") | PASS |
| AC-4 | New events are stamped 2 and every reader returns them as stored | `SnapshotUpcastIntegrationTest#newEventsAreStampedVersionTwoAndReadAsStored`: every row has `schema_version = 2`. For each row, the events endpoint, `replayAt` and `OutboxPayloads.resolve` equal the stored JSON decoded without upcasting, and the projection-rebuild row equals the stored fill snapshot's values. `OrderEventSchemaVersionTest#currentSchemaVersionIsTwo` | PASS |
| AC-5 | Upcasting reads leave stored rows byte-for-byte unchanged | `SnapshotUpcastIntegrationTest#upcastingReadsLeaveStoredRowsUnchanged` compares `order_snapshot::text` and `schema_version` before and after the events endpoint, `replay`, `replayAt` and a rebuild. For the outbox reader, `aLegacyPointerPublishesTheEventVersion` compares the stored row before and after | PASS |
| AC-6 | A row at `CURRENT + 1` is refused by every reader: error names both versions; nothing returned or published; 5xx problem | `SnapshotUpcastIntegrationTest#aNewerRowIsRefusedByEveryReader`: 500 `application/problem+json` with `type` `urn:oms:error:unsupported-event-schema-version`, a detail naming both versions, `storedVersion`/`currentVersion`, and no `orderSnapshot`; `replay` throws, naming both versions and the order; the rebuild throws and the projection is unchanged. `PointerOutboxIntegrationTest#aPointerToANewerRowFailsAndPublishesNothing`: the row is parked, `lastError` names both versions, nothing is published. Unit tests: `OrderSnapshotCodecTest#refusesANewerRowBeforeParsing` and `SnapshotUpcastChainTest#refusesANewerVersionNamingBoth` | PASS |
| AC-7 | A chain with a missing step fails when it is built | `SnapshotUpcastChainTest`: `#refusesAChainWithAMissingStep` (exact message "No upcast step from schema version 2 to 3 (CURRENT is 3)"), `#refusesAChainMissingItsFirstStep`, `#refusesDuplicateSteps`, `#refusesAStepBeyondCurrent`. `OrderSnapshotCodecTest#productionChainIsComplete`. The chain is built in the `@Component`'s constructor, so a broken chain stops context start | PASS |
| AC-8 | Every golden fixture decodes through the production decoder; a test-only step renames a field and retypes a value (string → number) with no value lost | `OrderEventSchemaVersionTest` (17 tests) over five fixtures: v1 ×2, v1 with Hibernate's epoch instants, v1 pre-SPEC-0027, v2. Methods: `#decodesEachFixtureThroughTheProductionDecoder`, `#fixtureLosesNoFieldOnRead`, `#legacyFixturesReadAsVersionOne`, `#v2FixtureReadsAsItsVersion`, `#preSpec0027FixtureGetsTheEventVersionAsTxNr`, `#hibernateWrittenInstantsSurviveTheUpcastPath`. `SnapshotUpcastRecipeTest#renameAndRetypeKeepEveryValue` (5 fixtures): `clOrdId` → `clientOrderId`, `transactTime` → epoch-millis number, every other value equal | PASS |

## Goal Assessment

The goal is to write and test the first upcaster, so that a rename or type change of an `Order` field
can be made without breaking the reading of older events. It is met:

- There is one production decoder (`OrderSnapshotCodec`) with a validated, ordered chain of steps
  registered in one place (`SnapshotUpcasters.STEPS`).
- `OrderEvent.orderSnapshot` is now the raw JSON string, so no production code can get an `Order`
  from a row without the codec. All four readers (replay, event-history API, projection rebuild,
  outbox pointers) and the test-scope decoder go through it.
- The first real step (v1 → v2, `txNr` := event version) runs in production, `CURRENT` is 2, and the
  ad hoc patch in `OrderReplayService` is gone.
- A rename and a type change are proven with a test-only step over every fixture, and the "how to add
  a step" recipe is documented in state-store.md.

Left out on purpose (proposal scope): upcast steps for the command (`transaction`) JSON, a backfill,
a real `Order` rename, redrive of refused outbox rows (SPEC-0099), and alerting (SPEC-0100).

One wording nuance on AC-8: the test-only step renames one field (`clOrdId`) and retypes another
(`transactTime`), rather than doing both to one field. The AC lists the two operations separately,
and each is proven. Doing both to one field is the same mechanism applied twice.

## Policy Review

Reviewed against `git diff` of the working tree plus the untracked files.

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | PASS | No contract file touched. |
| P-02 | Specification before code, generated models only | PASS | No API or message model change. `Order` is the existing oms-core entity. |
| P-03 | Never edit generated code | PASS | Only `OrderEventDtoMapper`'s annotations changed; MapStruct regenerates the implementation. |
| P-04 | Contracts evolve compatibly | PASS | No OpenAPI or Avro change. Only a corrected `txNr` value for pre-SPEC-0027 entries, and a new problem `type` URN inside the existing Problem+JSON shape. |
| P-05 | Every state change is recorded in the event log | PASS | The appender still writes every event in the same transaction, now stamped 2 and encoded by the codec. Replay and the reconciler read through the codec. |
| P-06 | Kafka only through the transactional outbox | PASS | `OutboxPayloads` only changes how it decodes. `KafkaOutboxArchitectureTest` passes; no allowed list was changed. |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change. The column definition is identical; only the Java field type changed (`ddl-auto: validate` passes in every integration test). |
| P-08 | Concurrency and idempotency are explicit | PASS | Optimistic locking is unchanged. The v1 → v2 step is idempotent (`TxNrIsEventVersionStepTest#isIdempotentOnACompliantSnapshot`). Reads never write (AC-5). |
| P-09 | Commands and queries stay separate | PASS | `OrderSnapshotDtoConverter` and the codec depend on no command model, processor, task, appender or outbox staging. `CommandQuerySeparationArchitectureTest` passes. |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No state change. The removed `toBuilder().txNr(...)` was the only builder use in the readers. `StateTransitionArchitectureTest` passes with the exception list unchanged. |
| P-11 | Layering and conventions | PASS | New package `org.example.oms.service.eventlog`; constructor injection; MapStruct `@Named` converter, like `CommandJsonConverter`. `LayeringArchitectureTest` passes. |
| P-12 | Jackson 3 only | PASS | The new classes use `tools.jackson.databind` only. |
| P-13 | Errors and validation follow the framework specs | PASS | `GlobalExceptionHandler#handleUnsupportedEventSchemaVersion` returns a 500 `ProblemDetail` with a dedicated type, title, `storedVersion`, `currentVersion` and `timestamp`, and logs at error. The relay records the failure in `lastError` and parks the row. Nothing is swallowed. |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Every AC maps to a passing test (table above). |
| P-15 | Observability | PASS | A refusal is logged at error by the handler. The relay's existing failure logging and park metrics cover pointers. Alerting is SPEC-0100. |
| P-16 | Security | N/A | No input boundary, secret or entitlement involved. The stored JSON is server-written. |
| P-17 | Simplicity and dependencies | PASS | No new dependency or build change. Five small classes, one converter and one handler. |
| P-18 | Modules build standalone | PASS | Only oms-core code changed. `./gradlew check` in oms-core passes. |
| P-19 | Documentation follows behaviour | PASS | Updated pages: `architecture/concepts/state-store.md` (upcasting section rewritten), `delivery/testing.md` (golden fixtures, recipe), `architecture/concepts/target-architecture.md` (`order_events` row) and `domain/interfaces/query-api.md` (corrected `txNr`, new 500 problem). okf-check: 0 errors. |

## Independent Review

The spec-reviewer agent's verdict was **MET**. Its findings, and what was done with each:

1. **[minor] `codecEncodesWhatHibernateWrote` no longer tests what its name says.** After T-5 the
   appender writes through the codec, so the test compared codec output with codec output.
   **Fixed:** renamed to `storedSnapshotsRoundTripThroughTheCodec`, and its Javadoc now says what it
   guards. The Hibernate-format check moved to finding 2's fixture. (T-4 ran the original comparison
   while Hibernate still wrote the snapshots, and it passed.)
2. **[minor] No test ran a snapshot in the format Hibernate actually wrote (instants as epoch-second
   decimals) through the upcast path.** **Fixed:** added a fifth golden fixture,
   `legacy-hibernate-epoch-instants-event.json`, with nanosecond epoch decimals.
   - `OrderEventSchemaVersionTest#hibernateWrittenInstantsSurviveTheUpcastPath` asserts the exact
     instants.
   - The no-loss check and the recipe test compare epoch decimals and ISO text as instants.
3. **[minor] The AC-4 test did not check the projection rebuild.** **Fixed:**
   `newEventsAreStampedVersionTwoAndReadAsStored` now rebuilds and compares the projection row's
   clOrdId, account, state, orderQty, cumQty and avgPx with the stored fill snapshot.
4. **[minor] `domain/interfaces/query-api.md` did not mention the corrected `txNr` or the new 500
   problem.** **Fixed:** added a paragraph that links to state-store.
5. **[minor] The AC-3 test would also pass before the change, since `eventId` comes from the outbox
   row.** **Accepted and recorded** in the AC-3 row above. The relay's routing through the codec is
   proven by `aPointerToANewerRowFailsAndPublishesNothing`. `OrderMessage` has no `txNr` to observe.
6. **[info] verification.md was unfilled, and the first verify run reused cached results.**
   **Resolved:** after the fixes, `spec verify` ran the full `./gradlew check` again (732 s, all
   green), and this file is filled in.

## Automated Evidence

`evidence/last-run.json`:
- ran at 2026-12-05T12:14:59Z; result **pass**; modules oms-core and oms-knowledge-base;
- policy check: PASS, no errors or warnings (scope: changes since main, merge-base 15c48249);
- `./gradlew check` in oms-core: exit 0 after 732 s (`evidence/oms-core-1.log`). It ran the unit
  tests, the ArchUnit P-06/P-09/P-10/P-11 suites, and every integration test, with the replay
  harness included.

Also: `node tools/okf-check/okf-check.mjs oms-knowledge-base` gives 0 errors. The warnings are
pre-existing drift warnings on unrelated pages.

## Follow-ups

- Once SPEC-0109's rule set is extended, consider an ArchUnit rule that `OrderEvent.getOrderSnapshot()`
  is read only by `org.example.oms.service.eventlog` (plus `OutboxPayloads`' null check). Today the
  `String` type already prevents a decode that bypasses the codec.
- The first change of a command shape will need a command-side upcast mechanism. It is out of scope
  here: v1 → v2 is the identity on commands.

## Verdict

Verdict: GOAL MET
