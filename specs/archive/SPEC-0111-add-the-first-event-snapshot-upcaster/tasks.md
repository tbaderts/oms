# Tasks — SPEC-0111: Add the first event snapshot upcaster

> **Stage 3 of 3 — the executable plan.** The implement stage works top to bottom and ticks each
> box only when its `verify:` check passes. Keep tasks small (one focused change, about one
> red→green cycle) and in dependency order:
>
> 1. Contracts (oms-contracts) and regeneration
> 2. Migration (new Liquibase changelog)
> 3. Behaviour, one task per AC or slice: write the failing test, implement, make it green
> 4. Wiring: API, messaging, configuration
> 5. Observability (logs, metrics)
> 6. Knowledge base and docs
> 7. Full verification (`spec verify`)
>
> Format, which the gate parses:
>
> ```
> - [ ] **T-1** Imperative summary (AC-1, AC-2)
>   - files: path/one.java, path/two.yaml
>   - verify: `./gradlew test --tests 'org.example.oms…SomeTest'` passes
> ```
>
> Every AC must be covered by at least one task, and every task needs a `verify:` line. Tasks may
> be added during implementation; record why under Notes.

## Tasks

All commands run from `oms-core/` unless they start with `node`.

- [x] **T-1** Add the step interface and the v1→v2 step, test first (AC-1)
  - files: oms-core/src/main/java/org/example/oms/service/eventlog/SnapshotUpcastStep.java, oms-core/src/main/java/org/example/oms/service/eventlog/TxNrIsEventVersionStep.java, oms-core/src/test/java/org/example/oms/service/eventlog/TxNrIsEventVersionStepTest.java
  - Write `TxNrIsEventVersionStepTest#setsTxNrToTheEventVersion`, `#isIdempotentOnACompliantSnapshot`, `#setsTxNrWhenAbsent` (red), then implement `SnapshotUpcastStep` (`fromVersion()`, `apply(ObjectNode, long)`) and `TxNrIsEventVersionStep` (`fromVersion() = 1`, `put("txNr", eventVersion)`), Jackson 3 only.
  - verify: `./gradlew test --tests 'org.example.oms.service.eventlog.TxNrIsEventVersionStepTest'` passes

- [x] **T-2** Add the validated upcast chain and the newer-version exception, test first (AC-6, AC-7)
  - files: oms-core/src/main/java/org/example/oms/service/eventlog/SnapshotUpcastChain.java, oms-core/src/main/java/org/example/oms/service/eventlog/UnsupportedEventSchemaVersionException.java, oms-core/src/test/java/org/example/oms/service/eventlog/SnapshotUpcastChainTest.java
  - Write `SnapshotUpcastChainTest#refusesAChainWithAMissingStep` (steps {1→2}, `current = 3` → "No upcast step from schema version 2 to 3 (CURRENT is 3)"), `#refusesDuplicateSteps`, `#refusesAStepBeyondCurrent`, `#refusesANewerVersionNamingBoth`, plus null → 1, `< 1` refused, steps applied in order (red). Then implement the constructor validation, `effectiveVersion`, `upcast`, `current()` and `UnsupportedEventSchemaVersionException extends IllegalStateException` with `storedVersion()`/`currentVersion()`, exactly as in design Approach §2.
  - verify: `./gradlew test --tests 'org.example.oms.service.eventlog.SnapshotUpcastChainTest'` passes

- [x] **T-3** Register the production step, bump CURRENT to 2 and add OrderSnapshotCodec, test first (AC-4, AC-6, AC-7)
  - files: oms-core/src/main/java/org/example/oms/service/eventlog/SnapshotUpcasters.java, oms-core/src/main/java/org/example/oms/service/eventlog/OrderSnapshotCodec.java, oms-core/src/main/java/org/example/oms/model/OrderEventSchemaVersion.java, oms-core/src/test/java/org/example/oms/service/eventlog/OrderSnapshotCodecTest.java, oms-core/src/test/java/org/example/oms/model/OrderEventSchemaVersionTest.java
  - Write `OrderSnapshotCodecTest#productionChainIsComplete`, `#refusesANewerRowBeforeParsing` (unparseable JSON at `CURRENT + 1` still throws `UnsupportedEventSchemaVersionException` naming both versions and the order), fast path at CURRENT, upcast of a v1 string, `encode`/`decode` round trip; and `OrderEventSchemaVersionTest#currentSchemaVersionIsTwo` (red). An existing assertion of `CURRENT == 1` is replaced.
  - Implement `SnapshotUpcasters.STEPS = List.of(new TxNrIsEventVersionStep())`, `CURRENT = 2` (Javadoc names the v1→v2 step), and `@Component OrderSnapshotCodec` with its own `JsonMapper.builder().build()`, no-arg constructor from `STEPS`/`CURRENT`, `withChain`, `decode(String, Integer, long, String)`, `upcast(JsonNode, Integer, long)`, `encode(Order)`, `currentVersion()`. `decode(OrderEvent)` comes in T-5, once the field is a `String`.
  - verify: `./gradlew test --tests 'org.example.oms.service.eventlog.*' --tests 'org.example.oms.model.OrderEventSchemaVersionTest'` passes

- [x] **T-4** Characterise the codec's encoding against what Hibernate writes today (design risk "encoding")
  - files: oms-core/src/test/java/org/example/oms/integration/SnapshotUpcastIntegrationTest.java
  - Create `SnapshotUpcastIntegrationTest extends AbstractFillFlowIntegrationTest` with `#codecEncodesWhatHibernateWrote`, run while `OrderEventAppender` still hands Hibernate the `Order`. Compare the JDBC `order_snapshot::text` of a created-and-filled order (instants and decimals present) with `new OrderSnapshotCodec().encode(order)` as JSON trees: same field set, equal values, instants compared as instants, numbers as decimals. The requester accepted that new rows may store dates in a different text format, so a textual date difference is not a failure; a missing field or a different value is, and then the codec mapper is configured to match before T-5.
  - verify: `./gradlew integrationTest --tests 'org.example.oms.integration.SnapshotUpcastIntegrationTest'` passes on the unchanged appender

- [x] **T-5** Store the snapshot as raw JSON and route the writer and all four readers through the codec (AC-1, AC-2, AC-3, AC-4)
  - files: oms-core/src/main/java/org/example/oms/model/OrderEvent.java, oms-core/src/main/java/org/example/oms/service/eventlog/OrderSnapshotCodec.java, oms-core/src/main/java/org/example/oms/service/OrderEventAppender.java, oms-core/src/main/java/org/example/oms/service/OrderReplayService.java, oms-core/src/main/java/org/example/oms/mapper/OrderSnapshotDtoConverter.java, oms-core/src/main/java/org/example/oms/mapper/OrderEventDtoMapper.java, oms-core/src/main/java/org/example/oms/projection/ProjectionRebuilder.java, oms-core/src/main/java/org/example/oms/service/OutboxPayloads.java, oms-core/src/test/java/org/example/oms/model/OrderSnapshots.java, oms-core/src/test/java/org/example/oms/service/OrderReplayServiceTest.java, oms-core/src/test/java/org/example/oms/mapper/OrderEventDtoMapperTest.java, oms-core/src/test/java/org/example/oms/service/OrderEventAppenderTest.java, and the integration tests that build or read `orderSnapshot` (EventMetadata, ExecutionLifecycle, OrderEventQuery, OrderExecutionPublication, OrderTreeRipple, PointerOutbox, TwoInstance)
  - Test first: replace the `txNr` patch test in `OrderReplayServiceTest` with `#replayAtDecodesThroughTheCodec` (mocked repository returns a v1 row with stale `txNr`; `replayAt` returns `txNr == version`), and adapt `OrderEventDtoMapperTest` to a `String` snapshot (red: does not compile).
  - Then, per design Approach §1 and "Readers changed": `OrderEvent.orderSnapshot` becomes `String` (same `@JdbcTypeCode`/`@Column`); add `codec.decode(OrderEvent)`; the appender writes `snapshotCodec.encode(order)` after `order.setTxNr(version)`; `replayAt` maps through `snapshotCodec::decode` and the `toBuilder().txNr(...)` patch and its Javadoc remark go; new `@Component OrderSnapshotDtoConverter#toSnapshotDto` plus `@Mapping(target = "orderSnapshot", source = "event", qualifiedByName = "toSnapshotDto")`; `ProjectionRebuilder` decodes each fill once and `reversalRecord` takes the decoded `Order`; `OutboxPayloads.snapshotOf` keeps its null check and returns `snapshotCodec.decode(event)`.
  - Add the test helper `OrderSnapshots.json(Order)` and switch every `orderSnapshot(Order)` call site to it; assertions that read `getOrderSnapshot()` decode through the codec.
  - verify: `./gradlew compileTestJava` succeeds and `./gradlew test --tests 'org.example.oms.service.OrderReplayServiceTest' --tests 'org.example.oms.mapper.OrderEventDtoMapperTest' --tests 'org.example.oms.service.OrderEventAppenderTest'` passes

- [x] **T-6** Make the test-scope StoredEventDecoder delegate to the codec and add the two new golden fixtures (AC-8)
  - files: oms-core/src/test/java/org/example/oms/replay/StoredEventDecoder.java, oms-core/src/test/resources/fixtures/order-events/legacy-pre-spec-0027-txnr-event.json, oms-core/src/test/resources/fixtures/order-events/v2-fill-event.json, oms-core/src/test/java/org/example/oms/model/OrderEventSchemaVersionTest.java
  - Write the fixtures (pre-SPEC-0027: no `schema_version`, `version` 3, snapshot `txNr` 17, with `transactTime`; v2: `schema_version` 2, `txNr == version`, with `transactTime`); the two existing fixtures stay unchanged. Parameterise `OrderEventSchemaVersionTest` over all four: `#decodesEachFixtureThroughTheProductionDecoder`, `#fixtureLosesNoFieldOnRead` (applies the `txNr := version` correction to the fixture before comparing), `#legacyFixturesReadAsVersionOne`, `#v2FixtureReadsAsItsVersion`, `#preSpec0027FixtureGetsTheEventVersionAsTxNr` (red).
  - Then `StoredEventDecoder` keeps its public API, gains a constructor taking an `OrderSnapshotCodec` (default: the production codec), decodes the snapshot through it, delegates `effectiveVersion` to the production chain, decodes the command as before, and points its Javadoc and "steps go here" comment to `SnapshotUpcasters`. `ReplayHarness` is untouched.
  - verify: `./gradlew test --tests 'org.example.oms.model.OrderEventSchemaVersionTest'` passes

- [x] **T-7** Prove a rename and a type change with a test-only step (AC-8)
  - files: oms-core/src/test/java/org/example/oms/service/eventlog/SnapshotUpcastRecipeTest.java
  - Write `SnapshotUpcastRecipeTest#renameAndRetypeKeepEveryValue`, parameterised over the four fixtures, with a nested test-only `RenameClOrdIdRetypeTransactTimeStep` (2→3: `clOrdId` → `clientOrderId`; `transactTime` ISO string → epoch-millis number) in a chain of `SnapshotUpcasters.STEPS` plus that step, `current = 3`, via `OrderSnapshotCodec.withChain`. On `codec.upcast(...)`: `clientOrderId` equals the fixture's `clOrdId`, no `clOrdId`, `transactTime` is a number equal to `Instant.parse(...).toEpochMilli()` where present, every other value present and equal.
  - verify: `./gradlew test --tests 'org.example.oms.service.eventlog.SnapshotUpcastRecipeTest'` passes

- [x] **T-8** Prove the event-history API corrects a legacy txNr (AC-1)
  - files: oms-core/src/test/java/org/example/oms/integration/SnapshotUpcastIntegrationTest.java
  - Add `#eventHistoryCorrectsALegacyTxNr`: create and fill through the API, make version 2 legacy with `jdbc.update("update order_events set schema_version = null, order_snapshot = jsonb_set(order_snapshot, '{txNr}', '17') where order_id = ? and version = ?", …)`, then `GET /api/query/orders/{id}/events`: that entry's `orderSnapshot.txNr == version`, and every other field equals the JDBC-read stored JSON (numbers compared as decimals). Fix production code only if it fails.
  - verify: `./gradlew integrationTest --tests 'org.example.oms.integration.SnapshotUpcastIntegrationTest.eventHistoryCorrectsALegacyTxNr'` passes

- [x] **T-9** Prove replay and projection rebuild read a legacy latest row as its version (AC-2)
  - files: oms-core/src/test/java/org/example/oms/integration/SnapshotUpcastIntegrationTest.java
  - Add `#replayAndRebuildReadALegacyRowAsItsVersion`: two fills, rebuild the `order_execution` projection and capture its rows, make all of the order's events legacy (latest included), assert `OrderReplayService.replay(id).get().getTxNr()` equals the latest version and a second rebuild gives rows equal to the first (ids and values).
  - verify: `./gradlew integrationTest --tests 'org.example.oms.integration.SnapshotUpcastIntegrationTest.replayAndRebuildReadALegacyRowAsItsVersion'` passes

- [x] **T-10** Prove new events are stamped version 2 and read exactly as stored (AC-4)
  - files: oms-core/src/test/java/org/example/oms/integration/SnapshotUpcastIntegrationTest.java
  - Add `#newEventsAreStampedVersionTwoAndReadAsStored`: create, fill to FILLED; every row has `schema_version = 2`; for each row the events endpoint's `orderSnapshot`, `replayAt(id, v)` and the `OutboxPayloads` resolution of a pointer to it (compared through `orderMessageMapper`) equal the stored JSON decoded without upcasting.
  - verify: `./gradlew integrationTest --tests 'org.example.oms.integration.SnapshotUpcastIntegrationTest.newEventsAreStampedVersionTwoAndReadAsStored'` passes

- [x] **T-11** Prove upcasting reads never rewrite stored rows (AC-5)
  - files: oms-core/src/test/java/org/example/oms/integration/SnapshotUpcastIntegrationTest.java
  - Add `#upcastingReadsLeaveStoredRowsUnchanged`: capture `order_snapshot::text, schema_version` of the legacy rows, run the events endpoint, `replay`, `replayAt` and a projection rebuild, then assert the captured values are byte-for-byte equal. The outbox reader's AC-5 check is in T-13.
  - verify: `./gradlew integrationTest --tests 'org.example.oms.integration.SnapshotUpcastIntegrationTest.upcastingReadsLeaveStoredRowsUnchanged'` passes

- [x] **T-12** Refuse a newer row in every reader with a dedicated problem response, test first (AC-6)
  - files: oms-core/src/test/java/org/example/oms/integration/SnapshotUpcastIntegrationTest.java, oms-core/src/main/java/org/example/oms/api/GlobalExceptionHandler.java
  - Write `#aNewerRowIsRefusedByEveryReader` (latest event at `schema_version = codec.currentVersion() + 1`): the events endpoint returns 500 `application/problem+json`, `type` `urn:oms:error:unsupported-event-schema-version`, detail containing both versions, no `orderSnapshot`; `replay` throws `UnsupportedEventSchemaVersionException` naming both; the rebuild throws and projection rows are unchanged (red on type and detail).
  - Then add the `GlobalExceptionHandler` handler: 500 `ProblemDetail`, detail = the exception message, title "Unsupported Event Schema Version", properties `storedVersion`, `currentVersion`, `timestamp`, `log.error`, no `retryable`.
  - verify: `./gradlew integrationTest --tests 'org.example.oms.integration.SnapshotUpcastIntegrationTest.aNewerRowIsRefusedByEveryReader'` passes

- [x] **T-13** Prove a legacy outbox pointer publishes the event version and leaves the row unchanged (AC-3, AC-5)
  - files: oms-core/src/test/java/org/example/oms/integration/PointerOutboxIntegrationTest.java
  - Add `#aLegacyPointerPublishesTheEventVersion`: relay stopped, create an order, make the create event legacy with `txNr` 17, restart the relay; the ORDER record for that version has `eventId` (and `txNr` where carried) equal to the event version, not 17; the stored `order_snapshot` text and `schema_version` are unchanged afterwards.
  - verify: `./gradlew integrationTest --tests 'org.example.oms.integration.PointerOutboxIntegrationTest.aLegacyPointerPublishesTheEventVersion'` passes

- [x] **T-14** Prove a pointer to a newer row fails and publishes nothing (AC-6)
  - files: oms-core/src/test/java/org/example/oms/integration/PointerOutboxIntegrationTest.java
  - Add `#aPointerToANewerRowFailsAndPublishesNothing`: no ORDER record for that version reaches the topic, the outbox row's `lastError` names both versions, and the row is parked once its retry window passes (as in `aPointerWithNoTargetFailsAndHoldsItsAggregate`). Assert outcomes, not SPEC-0107 class names.
  - verify: `./gradlew integrationTest --tests 'org.example.oms.integration.PointerOutboxIntegrationTest'` passes (all methods)

- [x] **T-15** Re-run the regression tests that read or write snapshots (AC-4)
  - files: none (fix only what fails)
  - Decimal exactness, replay and projection rebuild must hold after the encoding switch.
  - verify: `./gradlew integrationTest --tests 'org.example.oms.integration.EventMetadataIntegrationTest' --tests 'org.example.oms.integration.DecimalPrecisionIntegrationTest' --tests 'org.example.oms.integration.ProjectionRebuildIntegrationTest' --tests 'org.example.oms.integration.OrderEventQueryIntegrationTest' --tests 'org.example.oms.integration.TwoInstanceIntegrationTest' --tests 'org.example.oms.replay.ReplayHarnessIntegrationTest'` passes

- [x] **T-16** Update the state-store upcasting section
  - files: oms-knowledge-base/architecture/concepts/state-store.md
  - "Event schema versions and upcasting": `CURRENT` is 2; the v1→v2 `TxNrIsEventVersionStep`; where the rule lives (`OrderSnapshotCodec`, `SnapshotUpcastChain`, `SnapshotUpcasters`; `StoredEventDecoder` delegates); the four production readers; refusal behaviour (unknown; newer → 500 problem, failed pointer, rolled-back rebuild, replay exception; missing step at startup); command JSON is the identity; the "how to add a step" procedure; new rows are encoded by the codec and may store dates in a different text format; remove "Production readers do not apply it yet".
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0 and the section names `TxNrIsEventVersionStep`, `SnapshotUpcasters` and CURRENT 2

- [x] **T-17** Update the testing page and the target-architecture row
  - files: oms-knowledge-base/delivery/testing.md, oms-knowledge-base/architecture/concepts/target-architecture.md
  - testing.md "Golden event fixtures": the four fixtures incl. v2 and pre-SPEC-0027; fixtures may carry `schema_version`; decoding through the production codec; the `txNr` correction in the no-loss check; `SnapshotUpcastRecipeTest` as the rename/retype recipe. target-architecture.md: add "(current 2; upcast on read, SPEC-0111)" to the `order_events` row only if the table's style allows.
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0 and testing.md lists all four fixture files

- [x] **T-18** Run the full oms-core check
  - files: none
  - verify: `cd oms-core && ./gradlew check` passes (unit and integration, replay harness included), with no `<failure>` in `build/test-results/test/` or `build/test-results/integrationTest/`

- [x] **T-19** Run spec verify
  - files: specs/changes/SPEC-0111-add-the-first-event-snapshot-upcaster/verification.md
  - verify: `node specs/tools/spec.mjs verify SPEC-0111` exits 0

## Notes

- **T-5 is larger than one red→green cycle on purpose.** Changing `OrderEvent.orderSnapshot` from
  `Order` to `String` does not compile until the appender, all four readers and about 20 test call
  sites follow, so splitting it would leave the tree uncompilable between tasks. Its unit tests are
  written first; each reader's behaviour is then proven one AC at a time in T-8..T-14.
- **CURRENT is bumped in T-3, together with registering the step.** The chain refuses a step at or
  beyond `CURRENT`, so `SnapshotUpcasters.STEPS` and `CURRENT = 2` cannot land separately.
- **T-4 runs before T-5** so the characterisation compares against the unchanged Hibernate encoding.
  Per the requester's plan-stage decision, a different date text format in new rows is accepted;
  only a lost field or a changed value blocks T-5.
- Planned against the code after SPEC-0107, 0106, 0108 and 0109 (implementation order). If 0108
  moved the `appendOrderEvent` call site, the `encode` call moves with it. If 0107 renamed relay
  error classes, T-14 still asserts outcomes only.
- No config, build, contract, migration or `specs/config.json` change (design D6, P-17). No task
  needs a human step; committing stays with the maintainer as usual.
- **Verify-stage review fixes (minor, spec-reviewer):** `codecEncodesWhatHibernateWrote` renamed to
  `storedSnapshotsRoundTripThroughTheCodec`, since after T-5 it compares codec output with codec
  output. The Hibernate-format check moved to a fifth golden fixture,
  `legacy-hibernate-epoch-instants-event.json` (instants as epoch-second decimals), with
  `OrderEventSchemaVersionTest#hibernateWrittenInstantsSurviveTheUpcastPath`.
  `newEventsAreStampedVersionTwoAndReadAsStored` also checks the projection rebuild. The query-api KB
  page documents the corrected `txNr` and the new 500 problem.
