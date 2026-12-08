# Design — SPEC-0111: Add the first event snapshot upcaster

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

**Today (all paths under `oms-core/src/main/java/org/example/oms/` unless noted).**

- `model/OrderEvent.java` maps `order_snapshot` as `@JdbcTypeCode(SqlTypes.JSON) Order orderSnapshot`.
  - Hibernate decodes the JSON straight into `Order` when it loads the entity, before any code can
    look at `schema_version`.
  - `Order` (`org/example/common/model/Order.java`) has `@JsonIgnoreProperties(ignoreUnknown = true)`.
  - So a renamed field is lost silently, and a retyped field fails inside Hibernate's load, where no
    upcast can intervene.
  - `transaction` is mapped the same way, as `Command`.
- `model/OrderEventSchemaVersion.CURRENT = 1`. `service/OrderEventAppender.appendOrderEvent` stamps
  it and passes the live `Order` as the snapshot (line ~166).
- Production readers of the snapshot:
  - `service/OrderReplayService.replayAt` reads `event.getOrderSnapshot()` and patches
    `toBuilder().txNr(event.getVersion())` (the SPEC-0027 ad hoc fix). `replay` delegates to it, and
    `service/reconciliation/EventLogReconciler.check` calls `replay`.
  - `service/OrderEventReadService` returns `OrderEvent`s. `api/OrderQueryController.getOrderEvents`
    maps them with `mapper/OrderEventDtoMapper`, which maps `orderSnapshot` through
    `QueryOrderDtoMapper.toOrderDto(Order)`. No `txNr` patch here: AC-1's bug.
  - `projection/ProjectionRebuilder.rebuild` passes `fill.getOrderSnapshot()` into
    `ProjectionContext`. `reversalRecord` reads `cumQty`/`leavesQty`/`avgPx` from it.
  - `service/OutboxPayloads.snapshotOf` returns `event.getOrderSnapshot()` for pointer ORDER rows.
    `resolve` turns any `RuntimeException` into `Resolution.failed`, which the relay retries, then
    dead-letters and parks under its existing policy (SPEC-0077, `PointerOutboxIntegrationTest
    #aPointerWithNoTargetFailsAndHoldsItsAggregate`).
- The upcasting rule exists only in test scope: `src/test/java/org/example/oms/replay/StoredEventDecoder.java`,
  used by `model/OrderEventSchemaVersionTest` (golden fixtures in
  `src/test/resources/fixtures/order-events/legacy-{create,execution}-event.json`) and by
  `replay/ReplayHarness`.
  - It decodes with a plain Jackson 3 `JsonMapper.builder().build()`. `service/command/LoadedOrders`
    and the reconciler's comparisons use the same mapper configuration.
- Errors: `api/GlobalExceptionHandler` maps unknown exceptions to a 500 Problem+JSON with the generic
  detail "An unexpected error occurred".

**Closest existing example.**
- `OrderEvent.changes` is already a jsonb column mapped as a raw `String` (`@JdbcTypeCode(SqlTypes.JSON)`),
  and is turned into an object only when read (`CommandJsonConverter.toChanges`). The snapshot
  follows the same pattern.
- `StoredEventDecoder` is the existing rule this design moves to main code.

**Knowledge base read.**
- `architecture/concepts/state-store.md` ("Event schema versions and upcasting").
- `delivery/testing.md` ("Golden event fixtures", "Replay harness").
- `framework/exception-handling.md`.
- The proposals of SPEC-0106, 0107, 0108 and 0109, which run before this ticket. None of them
  touches the event log readers, `OrderEvent` or the appender's snapshot (see Assumptions).

## Approach

Three pieces, one place each:

1. **The entity holds the raw JSON.**
   - `OrderEvent.orderSnapshot` changes type from `Order` to `String`, with the same
     `@JdbcTypeCode(SqlTypes.JSON) @Column(columnDefinition = "jsonb", name = "order_snapshot")`,
     as `changes` already is.
   - Hibernate then never decodes the snapshot, so no reader can get an `Order` from a row without
     the decoder. The type system enforces the "one decoder" rule, without an architecture test.
2. **An upcast chain** (new package `org.example.oms.service.eventlog`, plain Java, no Spring):
   - `SnapshotUpcastStep`, an interface:
     ```java
     public interface SnapshotUpcastStep {
         /** The schema version this step reads; it produces fromVersion() + 1. */
         int fromVersion();
         /** Pure JSON transformation of one snapshot. It may change and return its argument
          *  (the caller passes a private tree); it reads nothing else. */
         ObjectNode apply(ObjectNode snapshot, long eventVersion);
     }
     ```
   - `TxNrIsEventVersionStep implements SnapshotUpcastStep`: `fromVersion() = 1`;
     `apply` does `snapshot.put("txNr", eventVersion)`.
     - It is idempotent: a v1 row written after SPEC-0027 already has `txNr == version`.
     - It also sets `txNr` when a v1 snapshot has none (the existing golden fixtures).
   - `SnapshotUpcasters`, a final class holding `public static final List<SnapshotUpcastStep>
     STEPS = List.of(new TxNrIsEventVersionStep());`. This is **the one place steps are
     registered**.
   - `SnapshotUpcastChain`, built with `(List<SnapshotUpcastStep> steps, int current)`. The
     constructor validates and throws `IllegalStateException` on:
     - `current < 1`;
     - a step whose `fromVersion()` is `< 1` or `>= current`: "Upcast step v{f}→v{f+1} is beyond
       CURRENT {current}";
     - two steps with the same `fromVersion()`: "Two upcast steps from schema version {f}";
     - any `k` in `1..current-1` without a step: "No upcast step from schema version {k} to {k+1}
       (CURRENT is {current})". This is AC-7.

     Its methods:
     - `int effectiveVersion(Integer stored)`:
       - `null` gives 1;
       - `stored < 1` throws `IllegalStateException("Unknown event schema version " + stored)`;
       - `stored > current` throws `UnsupportedEventSchemaVersionException(stored, current)`;
       - otherwise it returns `stored`.
     - `ObjectNode upcast(ObjectNode snapshot, Integer stored, long eventVersion)` applies the steps
       from `effectiveVersion(stored)` up to `current - 1`, in order.
     - `int current()`.
   - `UnsupportedEventSchemaVersionException extends IllegalStateException`, with getters
     `storedVersion()` and `currentVersion()`. Its message always names both, e.g. "order_events
     row for order ORD-1 version 4 has schema version 3, newer than this build reads (CURRENT 2)".
     The order and version are included when the codec knows them.
3. **`OrderSnapshotCodec`** (`@Component`, same package): the production decoder and the only
   encoder.
   - It owns a private `JsonMapper.builder().build()` (Jackson 3, the configuration
     `StoredEventDecoder`, `LoadedOrders` and the replay harness already use against real rows) and
     a `SnapshotUpcastChain`.
   - Its public no-arg constructor builds the chain from `SnapshotUpcasters.STEPS` and
     `OrderEventSchemaVersion.CURRENT`. A broken chain therefore fails bean creation, and so
     application context start (AC-7).
   - `public static OrderSnapshotCodec withChain(SnapshotUpcastChain chain)` is for tests.
   - `Order decode(OrderEvent event)`: `null` when the stored snapshot is null; otherwise
     `decode(event.getOrderSnapshot(), event.getSchemaVersion(), event.getVersion(), event.getOrderId())`.
   - `Order decode(String json, Integer schemaVersion, long eventVersion, String orderId)`. It calls
     `effectiveVersion` first, so a newer row is refused before any parsing.
     - Fast path: `effectiveVersion == current` reads `json` straight into `Order`.
     - Otherwise it reads the tree, runs `chain.upcast`, then `treeToValue(Order.class)`.
     - It catches `UnsupportedEventSchemaVersionException` only to rethrow it with the order and
       version in the message. Nothing is swallowed.
   - `ObjectNode upcast(JsonNode snapshot, Integer schemaVersion, long eventVersion)` returns the
     upcast tree without decoding it. AC-8 asserts on this tree.
   - `String encode(Order order)` gives `json.writeValueAsString(order)`.
   - `int currentVersion()`.

**Readers changed** (one line each, except the query mapper):

| Reader | Change |
|---|---|
| `OrderReplayService.replayAt` | `.map(snapshotCodec::decode)`. The `toBuilder().txNr(...)` patch and its Javadoc remark are removed. A null snapshot still gives `Optional.empty()`. |
| `OrderEventDtoMapper` (query API) | New `@Component mapper/OrderSnapshotDtoConverter` with `@Named("toSnapshotDto") OrderDto toSnapshotDto(OrderEvent event)`, which returns `queryOrderDtoMapper.toOrderDto(snapshotCodec.decode(event))`. It is added to the mapper's `uses`, with `@Mapping(target = "orderSnapshot", source = "event", qualifiedByName = "toSnapshotDto")`. Without that mapping MapStruct cannot map `String` to `OrderDto` and fails compilation, so it cannot be forgotten. |
| `ProjectionRebuilder.rebuild` / `reversalRecord` | Each fill event's snapshot is decoded once with `snapshotCodec.decode(fill)` and passed to `ProjectionContext` and `reversalRecord` (which now takes the decoded `Order`). The codec is injected through the constructor. |
| `OutboxPayloads.snapshotOf` | Keeps its "no snapshot" check, then returns `snapshotCodec.decode(event)`. A refusal propagates into the existing `resolve` catch: `Resolution.failed`, so the relay retries, then dead-letters and parks. |

**Writer changed.** `OrderEventAppender` gets `OrderSnapshotCodec` through its constructor and
writes `.orderSnapshot(snapshotCodec.encode(order))` after `order.setTxNr(version)`, as today.
`OrderEventSchemaVersion.CURRENT` becomes **2** (its Javadoc names the v1→v2 step).

**Test-scope rule delegates.** `StoredEventDecoder` keeps its public API (`decode`, `decodeRow`,
`effectiveVersion`), so `ReplayHarness` is unchanged.
- It gets a constructor taking an `OrderSnapshotCodec`. The default one uses the production codec.
- It decodes the snapshot through `codec.decode(...)`, and `effectiveVersion` delegates to the
  production chain.
- The command is decoded as before (v1→v2 is the identity on commands).
- Its "upcast steps go here" comment and Javadoc point to `SnapshotUpcasters`.

```mermaid
flowchart LR
  A[OrderEventAppender] -- encode(Order), schema_version=2 --> DB[(order_events.order_snapshot jsonb)]
  DB -- String + schema_version + version --> C[OrderSnapshotCodec]
  C -- effectiveVersion / upcast v1→v2 … --> CH[SnapshotUpcastChain\nSnapshotUpcasters.STEPS]
  C --> R[OrderReplayService]
  C --> Q[OrderSnapshotDtoConverter → GET /orders/{id}/events]
  C --> P[ProjectionRebuilder]
  C --> O[OutboxPayloads → OutboxRelay]
  C --> T[StoredEventDecoder (test) → fixtures, ReplayHarness]
```

**What-Changes mapping.**

| Proposal bullet | Where |
|---|---|
| Production readers decode through the rule | `OrderSnapshotCodec` and the four reader changes. `StoredEventDecoder` delegates to it. |
| A chain of steps, registered in one place, missing step refused at build time | `SnapshotUpcasters.STEPS`, validated by the `SnapshotUpcastChain` constructor |
| v1→v2: `txNr` := event version; ad hoc patch removed | `TxNrIsEventVersionStep`; `OrderReplayService.replayAt` |
| `CURRENT` becomes 2 | `OrderEventSchemaVersion` |
| Newer version refused in production | `effectiveVersion` → `UnsupportedEventSchemaVersionException`; the 500 handler below |
| Stored rows never rewritten | The readers only read a `String` field that never changes, so Hibernate dirty checking finds nothing to flush. No backfill. |
| A test proves a rename and a type change | `SnapshotUpcastRecipeTest` with a test-only step (Test Strategy) |
| Knowledge base | See Knowledge Base Updates |

**Error response (AC-6, query API).** `GlobalExceptionHandler` gets a handler for
`UnsupportedEventSchemaVersionException`:
- 500 `ProblemDetail`, with the exception message as the detail;
- `type` `urn:oms:error:unsupported-event-schema-version`, `title` "Unsupported Event Schema Version";
- properties `storedVersion`, `currentVersion` and `timestamp`;
- `log.error` with the message.

It is a 5xx because the request is valid and the server cannot serve it. Retrying on the same build
will not help, so `retryable` is not set.

**How the load suite, smoke scripts and the browser e2e journey keep working.** The brief's
cross-ticket requirement names 0097, 0098, 0103 and 0104, not this ticket. This change alters no
endpoint, auth or payload shape, so all three keep working unchanged.

### Assumptions about earlier tickets (implementation order 0107 → 0106 → 0108 → 0109 → **0111**)

- **SPEC-0107** moves the Kafka error-policy classes into a library. The relay still turns a failed
  `OutboxPayloads.Resolution` into retries, then a dead letter and a parked row. AC-6's relay test
  asserts that outcome (not published, `lastError` names the versions, eventually parked), not class
  names.
- **SPEC-0106 / SPEC-0108** change command dispatch and pipeline task order. Neither changes
  `OrderEventAppender.appendOrderEvent`'s snapshot or stamping. If 0108 moves the call site, the
  `encode` call moves with it.
- **SPEC-0109** adds ArchUnit tests for P-06/P-09/P-10/P-11.
  - The new classes break none of them: the codec depends only on `Order`, `OrderEvent` and
    Jackson, not on `org.example.common.model.cmd`, outbox staging or tasks; constructor injection
    only; packages under `org.example.oms`.
  - P-09: `OrderSnapshotDtoConverter` sits on the query side and depends on the codec, which is not
    a command-side class. If 0109's P-09 rule names `OrderEventAppender`, the codec is not affected,
    because the appender depends on the codec and not the other way round.
  - No new architecture rule is added. Typing the field as `String` already prevents reading the
    snapshot outside the codec (the proposal's deferred question).
- **SPEC-0103 and later** tickets that change `Order`'s shape follow the "how to add a step"
  procedure this ticket documents. Additive fields need no step.

## Contract Changes

None. `oms-query-api.yml` `OrderEventDto.orderSnapshot` (`$ref: OrderDto`) is unchanged.
- Pre-SPEC-0027 entries now return `txNr` equal to `version`. That is a correction of a value, not a
  change of shape.
- The new problem `type` URN is a value of the existing Problem+JSON shape that the generic 500
  handler already returns.
- No Avro change: `OrderMessage` is built from the decoded `Order` exactly as before.

## Data & Persistence

- **No migration.** `order_events.schema_version` (changelog `014-order-events-schema-version.yaml`)
  is reused. New rows get 2. Old rows keep null or 1, and there is no backfill.
- **Entity mapping.** `OrderEvent.orderSnapshot`: `Order` → `String`.
  - The column definition is identical, so `ddl-auto: validate` is unaffected.
  - Hibernate passes a `String` through its JSON format mapper verbatim, in both directions
    (precedent: `changes`).
- **Encoding of new rows.** New rows are encoded by the codec's Jackson 3 mapper instead of
  Hibernate's configured JSON format mapper. Field names and values are the same, because both
  serialise the same `Order` getters.
  - A representation difference is possible (for example `Instant` as an ISO string rather than
    numeric seconds).
  - It is safe both ways:
    - the codec's Jackson 3 mapper reads both forms (the replay harness already decodes real rows
      written by Hibernate with this mapper);
    - the previous build's Hibernate mapper reads ISO-8601 instants and plain decimals, so rollback
      stays safe.
  - The plan's first task pins this with a characterisation test (Test Strategy, "encoding"), run
    against the current build before the appender changes.
- **AC-5.** Readers never assign the field. `OrderReplayService` and `OrderEventReadService` are
  `readOnly`. `ProjectionRebuilder`'s transaction writes only projection rows. `OutboxPayloads`
  updates only outbox rows.
- Optimistic locking and unique constraints are unchanged (P-08).

## Events & Messaging

- `order_events`: no new event types. Every appended row now carries `schema_version = 2`. The
  snapshot content is unchanged: `txNr` already equals `version` since SPEC-0027.
- Outbox and Kafka:
  - Pointer ORDER rows for legacy events now publish `eventId`/`txNr` = event version (AC-3). This
    corrects only rows staged before SPEC-0047 whose event is pre-SPEC-0027.
  - Payload rows are not affected.
  - A pointer to a row of a newer schema version fails resolution. It goes through the existing
    retry → dead letter → park policy and is never published (AC-6). Redrive is SPEC-0099.
- No consumer-side idempotency change. Ordering is unchanged, because a refused row holds its
  aggregate as any failed pointer does today.

## Domain, State & Orchestration

None for state transitions and pipelines: no state machine or task change (P-10).

Validation and errors:
- Unknown stored version (`< 1`): `IllegalStateException`, which surfaces as the generic 500 on the
  API.
- Newer version: `UnsupportedEventSchemaVersionException`, which surfaces as a dedicated 500 problem
  on the API, a failed resolution on the relay, a rolled-back rebuild (the `@Transactional` rebuild
  throws, so the projection is unchanged), and an exception from `replay`.
  - `EventLogReconciler.scheduled` already catches and logs a failed run.
- Broken chain: `IllegalStateException` at codec construction, so the application context fails to
  start.

## Alternatives & Decisions

- **D1 — Raw `String` field on the entity, decoded by the codec (chosen).**
  - Rejected: **keep `Order orderSnapshot` and add a read-only raw mirror** (a second field on the
    same column with `insertable = false, updatable = false`). Hibernate would still decode the
    `Order` field on every load. A retyped field would then fail inside Hibernate before any step
    could run, and a renamed one would still be decoded silently wrong wherever the old getter is
    used. That defeats the ticket.
  - Rejected: **a custom Hibernate `FormatMapper` that upcasts.** It sees only the JSON, not the
    row's `schema_version` or `version`, so it cannot apply the v1→v2 step or refuse a newer row.
  - Rejected: **native/JDBC queries in each reader.** They would duplicate four repository queries
    and leave the entity's typed field as a trap.
- **D2 — The first step is the SPEC-0027 `txNr` normalisation**, as the requester approved, not a
  field rename. A rename and a type change are proven by a test-only step (AC-8).
- **D3 — Steps are registered in a static list (`SnapshotUpcasters.STEPS`), not as Spring beans.**
  - The test-scope decoder, the golden-fixture test and the replay harness build the same chain
    without a Spring context.
  - A bean list would silently omit a step whose class is not scanned. The static list is the "one
    place" the proposal asks for.
- **D4 — The codec owns its own Jackson 3 `JsonMapper`**, not the Spring `ObjectMapper` bean.
  - Encoding and decoding stay deterministic and independent of web serialisation settings.
  - It is the configuration already proven against stored rows (golden fixtures, replay harness,
    `LoadedOrders`).
- **D5 — A dedicated 500 problem for a newer version.** The proposal accepted the generic 5xx, but
  the generic handler hides the message, and AC-6 asks the error to name both versions. The handler
  is small and follows `exception-handling.md`.
- **D6 — Fast path** when the row is already `CURRENT`: it is decoded straight from the string, with
  no tree pass. This keeps the relay's per-row cost as today for new rows.
- **Changed during implementation (small, local; approach unchanged):**
  - The codec's `JsonMapper` enables `USE_BIG_DECIMAL_FOR_FLOATS`, because the upcast path reads a
    tree, and a default tree holds decimals as doubles (`1.50` became `1.5`). With it, an upcast
    snapshot keeps every digit and scale. The fast path was unaffected either way. Same choice as
    `CommandJsonConverter.toChanges`.
  - `TxNrIsEventVersionStep` writes `txNr` only when the stored value is not already the event version,
    so it is truly idempotent: a compliant tree comes back equal, not with an int node replaced by a
    long one.
  - `OrderEventDtoMapper.toOrderEventDto`'s parameter is named `orderEvent`, because `source = "event"`
    resolved to the `OrderEvent.event` property, not the parameter.
  - `OrderSnapshotCodec` also exposes `effectiveVersion(Integer)`, so `StoredEventDecoder` reports the
    version a row is read as from the production chain.
  - AC-3: `OrderMessage` carries no `txNr`, only `eventId`, which the relay takes from the outbox row's
    aggregate version. The test asserts `eventId` and that the whole published record equals the one
    built from the row as stored before it was made legacy.
- No new dependency, no build or config change (P-17). No `specs/config.json`, `settings.gradle` or
  workflow edit.

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| The codec's encoding differs in representation from Hibernate's (instant format, decimal notation). | The characterisation test, written first, compares a row written by the current build with `codec.encode` of the same order. Equality is required up to instant/decimal equivalence; field set and values must match. Both builds read both forms. If an incompatibility shows up, the codec mapper is configured to match before the appender switches. |
| A decimal loses scale or digits on decode. | The fast path reads `BigDecimal` from JSON text exactly. `EventMetadataIntegrationTest#theEndpointReturnsChangesWithExactDecimals` and `DecimalPrecisionIntegrationTest` must stay green. |
| Many existing tests build `OrderEvent.builder().orderSnapshot(Order)` (about 20 call sites in 9 test classes). | Compile errors find each one. They switch to a test helper `OrderSnapshots.json(Order)` (src/test, `org.example.oms.model`), which calls `new OrderSnapshotCodec().encode(order)`. Assertions that read `getOrderSnapshot()` decode through the codec. |
| A newer row aborts a whole reconciliation run. | `scheduled()` already catches and logs. Newer rows appear only in a mixed-build rollback window, and alerting on that is SPEC-0100. Documented in state-store. |
| Relay throughput: decoding moves from Hibernate to the codec. | The fast path makes it one Jackson parse, as before. The SPEC-0101 load baseline runs last, after this ticket. |
| A later ticket adds a step but forgets to bump `CURRENT`, or the reverse. | The chain refuses steps `>= CURRENT` and gaps below it at construction, in unit tests and at context start. |

## Test Strategy

New and changed test classes (oms-core):
- Unit (`test`):
  - `org.example.oms.service.eventlog.SnapshotUpcastChainTest`
  - `org.example.oms.service.eventlog.TxNrIsEventVersionStepTest`
  - `org.example.oms.service.eventlog.OrderSnapshotCodecTest`
  - `org.example.oms.service.eventlog.SnapshotUpcastRecipeTest`
  - `org.example.oms.model.OrderEventSchemaVersionTest` (changed)
  - `OrderReplayServiceTest` and `OrderEventDtoMapperTest` (adapted)
- Integration (`integrationTest`, through `AbstractFillFlowIntegrationTest`):
  - `org.example.oms.integration.SnapshotUpcastIntegrationTest` (new)
  - `PointerOutboxIntegrationTest` (two new methods)

**Legacy rows** are made the way existing tests do it: create and fill through the API, then
`jdbc.update("update order_events set schema_version = null, order_snapshot = jsonb_set(order_snapshot, '{txNr}', '17') where order_id = ? and version = ?", …)`.
A newer row uses `schema_version = 3`. That is `OrderSnapshotCodec#currentVersion() + 1`, not a
literal.

**New golden fixtures:**
- `legacy-pre-spec-0027-txnr-event.json`: no `schema_version`, `version` 3, snapshot `txNr` 17, with
  `transactTime`.
- `v2-fill-event.json`: `schema_version` 2, snapshot `txNr` equal to `version`, with `transactTime`.

The existing two fixtures are unchanged.

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration | `SnapshotUpcastIntegrationTest#eventHistoryCorrectsALegacyTxNr` | After the legacy update of version 2, `GET /api/query/orders/{id}/events` returns that entry with `orderSnapshot.txNr == version`. Every other `orderSnapshot` field equals the stored JSON (read with JDBC), compared field by field, with numbers compared as decimals. |
| AC-1 | unit | `TxNrIsEventVersionStepTest#setsTxNrToTheEventVersion`, `#isIdempotentOnACompliantSnapshot`, `#setsTxNrWhenAbsent` | The step's contract |
| AC-2 | integration | `SnapshotUpcastIntegrationTest#replayAndRebuildReadALegacyRowAsItsVersion` | Two fills, then the `order_execution` projection is rebuilt and its rows captured. All the order's events are made legacy (stale `txNr`, null `schema_version`), with the latest one included. `OrderReplayService.replay(id).get().getTxNr()` equals the latest version. A second rebuild gives rows equal to the first (ids and values). |
| AC-2 | unit | `OrderReplayServiceTest#replayAtDecodesThroughTheCodec` (replaces the patch test) | With a mocked repository returning a v1 row with stale `txNr`, `replayAt` returns `txNr == version` |
| AC-3 | integration | `PointerOutboxIntegrationTest#aLegacyPointerPublishesTheEventVersion` | With the relay stopped, an order is created and the create event made legacy with `txNr` 17. On restart, the ORDER record for that version has `eventId` (and `txNr` where the message carries it) equal to the event version, not 17. The stored `order_snapshot` text and `schema_version` are unchanged afterwards (AC-5 for this reader). |
| AC-4 | integration | `SnapshotUpcastIntegrationTest#newEventsAreStampedVersionTwoAndReadAsStored` | Create, then fill to FILLED. Every row has `schema_version = 2`. For each row, the events endpoint's `orderSnapshot`, `replayAt(id, v)` and `OutboxPayloads` resolution of a pointer to it (through `orderMessageMapper` equality) equal the stored JSON decoded without upcasting. |
| AC-4 | unit | `OrderEventSchemaVersionTest#currentSchemaVersionIsTwo` | `CURRENT == 2` |
| AC-5 | integration | `SnapshotUpcastIntegrationTest#upcastingReadsLeaveStoredRowsUnchanged` | Captures `order_snapshot::text, schema_version` of the legacy rows, then runs the events endpoint, `replay`, `replayAt` and a projection rebuild. The captured values are byte-for-byte equal afterwards. The outbox reader is covered in AC-3's test. |
| AC-6 | integration | `SnapshotUpcastIntegrationTest#aNewerRowIsRefusedByEveryReader` | With the latest event at `schema_version = CURRENT + 1`: the events endpoint returns 500 `application/problem+json`, `type` `urn:oms:error:unsupported-event-schema-version`, detail containing "3" and "2", and no `orderSnapshot`. `replay` throws `UnsupportedEventSchemaVersionException` naming both versions. The rebuild throws and the projection rows are unchanged. |
| AC-6 | integration | `PointerOutboxIntegrationTest#aPointerToANewerRowFailsAndPublishesNothing` | A pointer to a newer row: no ORDER record for that version reaches the topic, the row's `lastError` names both versions, and the row is parked once its retry window passes (as in `aPointerWithNoTargetFailsAndHoldsItsAggregate`). |
| AC-6 | unit | `SnapshotUpcastChainTest#refusesANewerVersionNamingBoth`, `OrderSnapshotCodecTest#refusesANewerRowBeforeParsing` | Exception type and message. The codec refuses even when the JSON is unparseable, which proves nothing is decoded. |
| AC-7 | unit | `SnapshotUpcastChainTest#refusesAChainWithAMissingStep`, `#refusesDuplicateSteps`, `#refusesAStepBeyondCurrent`, `OrderSnapshotCodecTest#productionChainIsComplete` | Steps {1→2} with `current = 3` throw "No upcast step from schema version 2 to 3 (CURRENT is 3)" at construction. The production codec constructs (the same constructor Spring calls at context start). |
| AC-8 | unit | `OrderEventSchemaVersionTest` (parameterised over all four fixtures): `#decodesEachFixtureThroughTheProductionDecoder`, `#fixtureLosesNoFieldOnRead`, `#legacyFixturesReadAsVersionOne`, `#v2FixtureReadsAsItsVersion`, `#preSpec0027FixtureGetsTheEventVersionAsTxNr` | Every fixture decodes to `Order` through `StoredEventDecoder`, which delegates to the production codec. No field is lost, except the documented `txNr` := `version` correction, which the comparison applies to the fixture first. |
| AC-8 | unit | `SnapshotUpcastRecipeTest#renameAndRetypeKeepEveryValue` (parameterised over the fixtures) | A test-only `RenameClOrdIdRetypeTransactTimeStep` (2→3) renames `clOrdId` → `clientOrderId` and turns `transactTime` from an ISO string into an epoch-millis number. It runs in a chain with `SnapshotUpcasters.STEPS` and `current = 3`. For each fixture, `codec.upcast(...)` has `clientOrderId` equal to the fixture's `clOrdId` and no `clOrdId`. Where the fixture has `transactTime`, it is a JSON number equal to `Instant.parse(...).toEpochMilli()`. Every other fixture value is present and equal. |
| encoding (risk, not an AC) | integration | `SnapshotUpcastIntegrationTest#codecEncodesWhatHibernateWrote` (first task, run on the unchanged appender, then kept) | The JDBC text of an appended snapshot with instants and decimals equals `codec.encode(order)` up to instant and decimal equivalence |

Commands:
- `cd oms-core && ./gradlew test --tests 'org.example.oms.service.eventlog.*' --tests 'org.example.oms.model.OrderEventSchemaVersionTest'`
- `./gradlew integrationTest --tests 'org.example.oms.integration.SnapshotUpcastIntegrationTest' --tests 'org.example.oms.integration.PointerOutboxIntegrationTest'`

The full `./gradlew check` (replay harness included) closes the plan.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | comply | No contract file touched. |
| P-02 | Specification before code, generated models only | comply | No API or message change. `Order` is the existing oms-core entity, not a generated model. |
| P-03 | Never edit generated code | comply | Nothing under `build/generated*` changes. The MapStruct mapper changes through its interface annotations. |
| P-04 | Contracts evolve compatibly | comply | No OpenAPI or Avro change. Only a corrected value for pre-SPEC-0027 entries. |
| P-05 | Every state change is recorded in the event log | comply | The appender still writes every event in the same transaction, now stamped v2. Replay (reconciler, AC-2, AC-4) still reproduces state. |
| P-06 | Kafka only through the transactional outbox | comply | Publication stays in `OutboxRelay`. `OutboxPayloads` only changes how it decodes. |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change. The column mapping type changes in Java only, and the column definition is identical. |
| P-08 | Concurrency and idempotency are explicit | comply | Optimistic lock (`txNr`, `(order_id, version)`) unchanged. The v1→v2 step is idempotent. Reads never write the log (AC-5). |
| P-09 | Commands and queries stay separate | comply | The query path only reads through the codec. The codec depends on no command model, processor or outbox staging. |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No state change or transition. Decoding builds `Order` by deserialisation, not by setting state. |
| P-11 | Layering and conventions | comply | New classes in `org.example.oms.service.eventlog`; constructor injection; MapStruct for the DTO mapping via a `@Named` converter, like `CommandJsonConverter`. Follows the `changes` raw-JSON pattern. |
| P-12 | Jackson 3 only | comply | The codec and steps use `tools.jackson.databind` (`JsonMapper`, `ObjectNode`). No `com.fasterxml` import other than the existing annotations on `Order`. |
| P-13 | Errors and validation follow the framework specs | comply | A newer version gives a Problem+JSON 500 with a dedicated type URN through `GlobalExceptionHandler`. The relay records the failure. Nothing is swallowed. |
| P-14 | Test first, every AC proven by an automated test | comply | Every AC is mapped above to unit and integration tests. The plan orders the tests before each change. |
| P-15 | Observability | comply | The refusal is logged at error by the handler and by the relay's existing failure logging, with orderId and versions. Metrics: the relay's existing failure and park counters. Alerting is SPEC-0100. |
| P-16 | Security | n/a | No input boundary, secret or entitlement involved. The stored JSON is server-written. |
| P-17 | Simplicity and dependencies | comply | No new dependency or build change. Five small classes and one handler. D1–D6 record the choices. |
| P-18 | Modules build standalone | comply | oms-core only, and no contracts change, so there are no consumers to re-verify. `./gradlew check` in oms-core. |
| P-19 | Documentation follows behaviour | comply | The state-store and testing pages are updated in this ticket (below). |

## Knowledge Base Updates

- `oms-knowledge-base/architecture/concepts/state-store.md`, section "Event schema versions and
  upcasting":
  - `CURRENT` is **2**.
  - The v1→v2 step (`TxNrIsEventVersionStep`: `txNr` := event version, idempotent).
  - Where the rule lives now (`OrderSnapshotCodec`, `SnapshotUpcastChain`, `SnapshotUpcasters` in
    `org.example.oms.service.eventlog`; `StoredEventDecoder` delegates).
  - The production readers (replay, events endpoint, projection rebuild, outbox pointers).
  - Refusal behaviour: unknown, newer (500 problem / failed pointer / rolled-back rebuild), and a
    missing step at startup.
  - Command JSON: v1→v2 is the identity.
  - The "how to add a step" procedure: bump `CURRENT`, add the step to `SnapshotUpcasters.STEPS`,
    commit a fixture of the old shape, add a recipe-style test, and document the step here.
  - "Production readers do not apply it yet" is removed.
- `oms-knowledge-base/delivery/testing.md`, "Golden event fixtures":
  - the four fixtures, including the v2 and pre-SPEC-0027 ones;
  - fixtures may now carry `schema_version`;
  - decoding goes through the production codec;
  - the `txNr` correction in the no-loss check;
  - `SnapshotUpcastRecipeTest` as the rename/retype recipe.
- `oms-knowledge-base/architecture/concepts/target-architecture.md`: the `order_events` row mentions
  `schema_version`. Add "(current 2; upcast on read, SPEC-0111)" if the table's style allows, and
  otherwise leave it unchanged.
- `domain/model/` event-log pages do not describe `schema_version` (checked), so there is no change
  there.
- Check: `node tools/okf-check/okf-check.mjs oms-knowledge-base`.
