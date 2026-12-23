# Design — SPEC-0143: Keep a running notional on the order

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

All paths are under `oms-core/src/main/java/org/example/` unless they start with another folder.

- **The three sums** (`oms/repository/ExecutionRepository.java`): `sumNotionalByOrderId` and
  `sumNotionalByRootOrderId` sum `lastQty × lastPx` over the executions with status `APPLIED`.
  - `oms/service/execution/tasks/CalculateOrderQuantitiesTask.java` (line 82): on a fill, the sum
    of the order plus this fill, divided by the new `cumQty` at scale 8, `HALF_EVEN`. The result
    goes to the context (`calculatedAvgPx`); `UpdateOrderTask` saves it on the order.
  - `oms/service/execution/tasks/ApplyExecutionLifecycleTask.java` (line 60): on a bust, whack or
    correction, the sum less the target's notional plus the correcting one's; `avgPx` is null when
    `cumQty` is 0.
  - `oms/service/tree/RippleToParentTask.java` (lines 115 and 127): on a fill, bust, whack or
    correction of a market order, the sum over the client order's tree.
- **Trees have two levels.** A fill on a client order is refused (`ValidateExecutionTask`), a
  market order under a client order is placed with `OrderPlaceCmd`, and `RippleToParentTask` only
  changes a parent whose leg is `CLI`. So an order has fills of its own (a market order) or of its
  market orders (a client order), never both, and "each ancestor" is the one client order.
- **What the ripple knows.** `ParentEffects.of(childEvent, childBefore, childAfter, lastQty)`
  returns a `ParentEffect(kind, parentEvent, placeQtyDelta, cumQtyDelta)`. For a bust or
  correction, `cumQtyDelta` is the market order's `cumQty` after less before
  (`TreeLock.ORIGINAL`).
- **The order** (`common/model/Order.java`) is a Lombok `@SuperBuilder(toBuilder = true)`,
  `@Jacksonized` entity that ignores unknown JSON properties. Quantities and prices are
  `NUMERIC(18,8)` (changelog 008).
- **The snapshot.** `OrderEventAppender` stores the saved order as JSON in
  `order_events.order_snapshot` through `OrderSnapshotCodec`, at
  `OrderEventSchemaVersion.CURRENT` (2), and the field-level diff from the order as loaded in
  `changes` (`OrderChanges`, numbers compared by value).
- **Replay.** `oms/service/OrderReplayService.replayAt` decodes the snapshot of the highest
  version at or below the one asked for. `executionsAt` reads the executions in force at a version
  (`ExecutionRepository.findInForceAt`). Each event names the event that caused it
  (`caused_by_order_id`, `caused_by_version`): a client order's event caused by a fill, bust or
  correction names the market order and its version.
- **The reconciler** (`oms/service/reconciliation/EventLogReconciler.java`) compares, per sampled
  order, the `orders` row with `replay(orderId)` and checks the versions for gaps, in a read-only
  `REPEATABLE READ` transaction.
- **Repeated fills** are acknowledged by `DeduplicateExecutionTask` before any calculation runs.

Closest example: `avgPx` itself (SPEC-0041, SPEC-0022, SPEC-0030), whose three writers this change
touches, and changelog 023 with `OrderTreeMigrationIntegrationTest` for a backfilling migration.
Read: `oms-knowledge-base/domain/model/order-quantities.md`,
`domain/concepts/order-quantity-calculations.md`, `architecture/concepts/state-store.md` (Event
schema versions and upcasting).

## Approach

### 1. The field

```java
// common/model/Order.java
/**
 * Sum of lastQty × lastPx over the order's applied fills; for a client order, over its market
 * orders' fills. Exact: scale 16. avgPx is this divided by cumQty (SPEC-0143).
 */
public static final int NOTIONAL_SCALE = 16;   // 8 + 8: the product of two NUMERIC(18,8) is exact

@Builder.Default
@Column(nullable = false, precision = 38, scale = NOTIONAL_SCALE)
private BigDecimal notional = BigDecimal.ZERO.setScale(NOTIONAL_SCALE);
```

- The scale is a constant of the model, so `org.example.common.model` does not depend on a service
  package.

- Every order built in Java starts at 0 (the builder default), so no creation path changes.
  `OrderMapper` gets `@Mapping(target = "notional", ignore = true)` next to `avgPx`.
- It is not mapped to any DTO or Avro message. MapStruct ignores an unmapped source property.

### 2. One place for the arithmetic

A new final class `oms/service/execution/Notional.java`:

```java
public static BigDecimal of(BigDecimal lastQty, BigDecimal lastPx);   // lastQty × lastPx at Order.NOTIONAL_SCALE, RoundingMode.UNNECESSARY
public static BigDecimal avgPx(BigDecimal notional, BigDecimal cumQty); // null when cumQty is 0, else scale 8 HALF_EVEN
```

The three tasks use it, so the scale and the rounding of `avgPx` are stated once and stay what
they are today.

### 3. The three writers

| Task | Today | After |
|---|---|---|
| `CalculateOrderQuantitiesTask` | `sumNotionalByOrderId + lastQty × lastPx` | `order.getNotional() + Notional.of(lastQty, lastPx)`, put in the context as `calculatedNotional`; `avgPx = Notional.avgPx(…, newCumQty)` |
| `UpdateOrderTask` | saves `cumQty`, `leavesQty`, `state`, `avgPx` | also `.notional(context.getCalculatedNotional())` |
| `ApplyExecutionLifecycleTask` | `sumNotionalByOrderId − target + correction` | `order.getNotional() − Notional.of(target) + Notional.of(correction)`, saved with the order; `avgPx = Notional.avgPx(…, cumQty)` |
| `RippleToParentTask` | `sumNotionalByRootOrderId / cumQty` | `parent.getNotional() + effect.notionalDelta()`, saved with the client order; `avgPx = Notional.avgPx(…, cumQty)` |

- `OrderTaskContext` gains `calculatedNotional` next to `calculatedAvgPx`.
- `ParentEffect` gains `notionalDelta`:
  - for a fill, `Notional.of(lastQty, lastPx)` (`ParentEffects.of` takes the fill's `lastPx` as a
    new argument);
  - for a bust, whack or correction, the market order's `notional` after less before, the way
    `cumQtyDelta` is computed;
  - 0 for every other effect.
- `CalculateOrderQuantitiesTask` and `ApplyExecutionLifecycleTask` no longer use
  `ExecutionRepository` for the sum; `RippleToParentTask` loses the repository altogether.
- A subtraction that brings `cumQty` to 0 brings the notional to exactly 0, since the same exact
  products are taken off that were added. A notional below 0 is a fault: the three tasks throw
  `TaskExecutionException`, which rolls the command back (SPEC-0134).
- **The repeated fill (AC-6)** needs no code: it never reaches these tasks.

### 4. Replay

- New snapshots carry `notional`, because the codec writes every field of the order.
- **Snapshots written before this change have no `notional`** and decode with the default 0.
  `OrderReplayService.replayAt` completes them: when the decoded order has `cumQty` above 0 and a
  notional of 0, it sets the notional from the executions in force at that version, with one new
  query:
  ```java
  // ExecutionRepository
  @Query(nativeQuery = true, value = """
      SELECT coalesce(sum(x.last_qty * x.last_px), 0)
      FROM (SELECT cast(:orderId AS text) AS order_id, cast(:version AS bigint) AS v
            UNION ALL
            SELECT e.caused_by_order_id, max(e.caused_by_version)
            FROM order_events e
            WHERE e.order_id = :orderId AND e.version <= :version AND e.caused_by_order_id IS NOT NULL
            GROUP BY e.caused_by_order_id) k
      JOIN executions x ON x.order_id = k.order_id AND x.order_version <= k.v
       AND (x.busted_at_version IS NULL OR x.busted_at_version > k.v)""")
  BigDecimal notionalInForceAt(@Param("orderId") String orderId, @Param("version") long version);
  ```
  - The first branch is the order's own executions in force at the version, as `findInForceAt`
    reads them.
  - The second is, for a client order, each market order's executions in force at the latest
    version of it that the client's events up to there name as their cause. Every fill, bust and
    correction of a market order is rippled in its own transaction, so that version is the market
    order's state the client order reflects.
  - For a market order the second branch finds at most its client order, which has no executions.
- The rule "0 with `cumQty` above 0" needs no marker in the snapshot: a snapshot written by this
  change has a notional above 0 whenever `cumQty` is, unless every fill was at price 0, and then
  the query gives 0 as well.
- The other readers of snapshots (event history, projection rebuild, outbox pointers) do not use
  the notional and are unchanged.

### 5. The reconciler

`EventLogReconciler.check` gets a third check per sampled order, in the same read-only
transaction:

- expected = `sumNotionalByRootOrderId(orderId)` for a client order, `sumNotionalByOrderId(orderId)`
  for any other;
- when `row.getNotional().compareTo(expected) != 0`, the order is added to the inconsistent ones
  (once, also when the snapshot comparison found it) and a WARN line says
  `Event log inconsistent for order {}: running notional {} differs from the sum over its executions {}`.

The snapshot comparison that exists covers the notional as well, since `replay` now returns it.
The two sum queries stay for this check and for nothing else.

Mapping of the proposal's What Changes: the running notional → parts 1 and 3; `avgPx` derived →
part 2; fills, busts and corrections with their ripple → part 3; no sums → part 3; backfill → Data
& Persistence; replay → part 4; reconciler → part 5; unchanged `avgPx` → part 2 and AC-10.

## Contract Changes

None — no API or schema changes. `notional` is in no OpenAPI model and no Avro schema.

One visible side effect, not a contract: an event's `changes` (the free-form diff of the stored
order that `GET /api/query/orders/{orderId}/events` returns) lists `notional` when a fill, bust or
correction changes it, and with `from` null on the create event. That is the audit record of the
order's state and is wanted.

## Data & Persistence

New changelog `oms-core/src/main/resources/db/changelog/030-order-notional.yaml` (the next free
number when the ticket is implemented; SPEC-0142 claims one too), included at the end of
`db.changelog-master.yaml`. It starts with a `tagDatabase` changeset (`before-order-notional`), as
changelogs 027 to 029 do, then one changeset:

```sql
ALTER TABLE orders ADD COLUMN notional NUMERIC(38,16) NOT NULL DEFAULT 0;

-- A market order: its own applied executions.
UPDATE orders o SET notional = s.notional
FROM (SELECT order_id, sum(last_qty * last_px) AS notional
      FROM executions WHERE status = 'APPLIED' GROUP BY order_id) s
WHERE o.order_id = s.order_id;

-- A client order: the applied executions of its tree.
UPDATE orders o SET notional = s.notional
FROM (SELECT root_order_id, sum(last_qty * last_px) AS notional
      FROM executions WHERE status = 'APPLIED' AND root_order_id IS NOT NULL GROUP BY root_order_id) s
WHERE o.order_id = s.root_order_id AND o.leg = 'CLI';
```

- `NUMERIC(38,16)`: the product of two `NUMERIC(18,8)` values has 16 decimals and at most 20
  digits before the point, and an order's sum is bounded by `orderQty × the highest price`, so the
  column holds every sum exactly.
- The backfill counts the executions `sumNotionalByOrderId` and `sumNotionalByRootOrderId` count
  today. An order without applied executions keeps the default 0.
- The default stays on the column, so an order row inserted by a build that does not know the
  column is still valid.
- Rollback: `ALTER TABLE orders DROP COLUMN notional`.
- No applied changelog is edited (P-07). `order_events` is not touched: stored snapshots are never
  rewritten.
- **No schema version bump.** `OrderEventSchemaVersion.CURRENT` stays 2: the change adds a field,
  and the earlier build reads a snapshot with it (unknown properties are ignored). See D2.
- **Locking.** The `ALTER TABLE` with a constant default does not rewrite the table. The two
  updates lock the rows of filled orders for the length of the migration, which runs at startup
  before the application takes commands.

## Events & Messaging

None — no event, message or topic changes. The ORDER and EXECUTION messages are built by the Avro
mappers, which do not map `notional`. Event order and idempotency are untouched: the notional is
written in the transaction, and under the tree lock, that writes `cumQty` and `avgPx` today.

## Domain, State & Orchestration

- No state transition changes. The pipelines keep their tasks and their order.
- **Invariant:** for every order, `notional` equals the sum of `lastQty × lastPx` over its applied
  executions (a client order: its tree's), and `avgPx` equals `notional / cumQty` at scale 8,
  `HALF_EVEN`, or null when `cumQty` is 0. The fill path keeps it; the reconciler checks it.
- **Concurrency.** The client order's notional is read and written under the tree lock the ripple
  already holds, and every order write appends an event at the next version, so two concurrent
  fills cannot both add to the same value (the second fails on the version and is retried, as for
  `cumQty`).
- **Errors.** A notional that would fall below 0 is a `TaskExecutionException` (a fault, rolled
  back and retried or dead-lettered by the existing policy), not a refusal: it can only come from
  inconsistent data.

## Alternatives & Decisions

- **D1 — A running sum on the order, not a running average.** A running average
  (`avgPx × cumQty + …`) rounds at every fill and drifts. The sum is exact, which is why today's
  code sums; this keeps the exactness and drops the read.
- **D2 — No schema version bump; old snapshots are completed by replay.** Alternatives:
  - *Version 3 with an upcast step.* A step is a pure JSON transformation and cannot compute the
    sum, so it could only mark the field as missing, and replay would still need the query. The
    bump would also make every new event unreadable to the earlier build (it refuses newer
    versions), so a rollback would stall the relay on those rows. Rejected.
  - *Leave the notional out of the snapshot and always compute it on replay.* Rejected: the
    approved proposal wants replay to rebuild it without reading executions, and the snapshot
    would no longer be the whole order.
  - *Skip the notional when comparing an old snapshot.* Rejected: the proposal wants AC-8 to hold
    for orders from before the change.
- **D3 — One column.** An order has its own fills or its market orders', never both (Context), so
  one figure serves both, as `cumQty` and `avgPx` do.
- **D4 — The delta for the client order comes from the market order's notional before and after**
  for busts and corrections, and from the fill itself for a fill. Alternative: re-read the target
  execution in the ripple. Rejected: the difference is already in the context and mirrors
  `cumQtyDelta`.
- **D5 — The backfill is SQL in the changelog.** Alternative: fill lazily on an order's next fill.
  Rejected: the proposal asks for the backfill (AC-7), and a lazy fill would keep the sum query on
  the fill path.
- **D6 — The sum queries stay** for the reconciler (the proposal's deferred question).
- **D7 — `SqlCounter.statements(String regex)`** for AC-1, the same method SPEC-0142's design
  adds. Whichever ticket lands second drops its copy when it rebases.
- No new dependency and no build change.

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| An `avgPx` differs from today's in some sequence | `RunningNotionalEquivalenceTest` runs random sequences of fills, busts and corrections through both calculations; the existing `avgPx` tests keep their expected values (AC-10) |
| A path writes `cumQty` without the notional | The reconciler's new check finds it; the integration tests cover fill, bust, whack, correction and their ripples |
| The backfill and the fill path disagree on which executions count | Both use status `APPLIED`; `NotionalMigrationIntegrationTest` seeds a busted and a corrected fill |
| A test that lists an event's changed fields fails | `EventMetadataIntegrationTest` (fields set at creation) gains `notional`; `OrderChangesTest` builds its own JSON and is not affected |
| The legacy rule misreads a new snapshot | It only fires at notional 0 with `cumQty` above 0, where the query gives the right value in every case (Approach 4) |
| The changelog number is taken by SPEC-0142 landing first | The file, its changeset ids and its include line take the next free number before the ticket lands |
| Rolling the build back after fills were applied leaves stale notionals | Recorded in the knowledge base: after a rollback and a new upgrade, run the two backfill updates again. The reconciler reports such orders |

## Test Strategy

Integration tests extend `AbstractKafkaPostgresIntegrationTest` and run with
`./gradlew integrationTest`. Statement counts leave out sequence calls (`nextval`), which depend
on the id pools and not on the order.

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration | `FillNotionalIntegrationTest#the201stFillCostsWhatTheSecondCosts` (new, for a standalone market order and for a market order under a client order) | `SqlCounter.statements("(?i)\\bsum\\s*\\(")` is 0 during the 201st fill, and the statements other than `nextval` equal those of the second fill |
| AC-2 | unit + integration | `CalculateOrderQuantitiesTaskTest#notionalIsThePreviousPlusThisFill` (new); `FillNotionalIntegrationTest#fillsAddToTheRunningNotional` (new) | After 100 at 10.00, 50 at 10.10 and 25 at 9.95 the stored notional is 1,000.00, 1,505.00 and 1,753.75, and `avgPx` is `Notional.avgPx` of it |
| AC-3 | integration | `ExecutionBustIntegrationTest#bustTakesTheFillsNotionalOff` (new) | Busting the second of three fills lowers the notional by its product and gives the `avgPx` of the other two; with every fill busted the notional is 0 and `avgPx` is null |
| AC-4 | integration | `ExecutionCorrectionIntegrationTest#correctionMovesTheNotional` (new) | 100 at 10.00 corrected to 80 at 10.05: notional 1,000.00 → 804.00, `avgPx` 10.05 |
| AC-5 | unit + integration | `ParentEffectsTest#notionalDeltaOfAFillABustAndACorrection` (new); `OrderTreeRippleIntegrationTest#clientNotionalIsTheSumOfItsMarketOrdersFills` (new); `ExecutionTreeRippleIntegrationTest#bustAndCorrectionMoveTheClientsNotional` (new) | The client order's notional equals the sum of both market orders' fills, and its `avgPx` equals `sumNotionalByRootOrderId / cumQty` |
| AC-6 | integration | `FillNotionalIntegrationTest#aRepeatedFillLeavesTheNotional` (new) | After a fill is sent again with its `execId`, the notional and the version of the market order and of its client order are unchanged |
| AC-7 | integration | `NotionalMigrationIntegrationTest#backfillsFromAppliedExecutions` (new, built like `OrderTreeMigrationIntegrationTest`) | From the tag `before-order-notional` with seeded orders: a market order with applied, busted and corrected fills, a client order with two market orders, an unfilled order. After the changelog each notional equals the sum over its applied executions; the unfilled one is 0 |
| AC-8 | integration | `FillNotionalIntegrationTest#replayEqualsTheStoredNotional` (new); `FillNotionalIntegrationTest#aSnapshotWithoutANotionalReplaysWithItsExecutions` (new) | After fills, a bust and a correction, `replay(orderId).getNotional()` equals the row's, for a market order and its client order. With `notional` removed from the stored snapshots by SQL, replay still equals the row, and `replayAt` an earlier version equals the sum of the fills in force then |
| AC-9 | integration | `EventLogReconcilerIntegrationTest#findsANotionalThatDiffersFromItsExecutions` (new) | After an execution's `last_px` is changed by SQL, `reconcile()` lists the order, `oms.event_log.inconsistent` is above 0, and the captured log line names the order and both values. A client order is found the same way |
| AC-10 | unit + integration | `RunningNotionalEquivalenceTest#everySequenceGivesTheSummedAvgPx` (new, unit); existing: `CalculateOrderQuantitiesTaskTest#avgPxIsVolumeWeightedOverAppliedFills`, `#avgPxRoundsHalfEvenAtScale8`, `OrderTreeRippleIntegrationTest#fillsRippleToClientWithWeightedAvgPx`, `ExecutionBustIntegrationTest`, `ExecutionCorrectionIntegrationTest`, `ExecutionTreeRippleIntegrationTest#correctionRipplesCumQtyAndAvgPx` | Every expected `avgPx` in the existing tests is unchanged (the unit test's stubs of the sum become the order's notional; its expected values stay). The new test compares both calculations over 1,000 random sequences |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract involved |
| P-02 | Specification before code, generated models only | n/a | The field is on the entity only; no API or message model changes |
| P-03 | Never edit generated code | n/a | No generated code touched |
| P-04 | Contracts evolve compatibly | n/a | No contract changes |
| P-05 | Every state change is recorded in the event log | comply | The notional is written by the tasks that write `cumQty`, in the same save, and each save appends its event with the snapshot; stored snapshots are not rewritten |
| P-06 | Kafka only through the transactional outbox | n/a | Nothing is published |
| P-07 | Schema changes through new Liquibase changesets | comply | New changelog 030 with a rollback; no applied changelog edited |
| P-08 | Concurrency and idempotency are explicit | comply | Written under the tree lock and the version check that guard `cumQty`; a repeated fill is acknowledged before the calculation (AC-6) |
| P-09 | Commands and queries stay separate | n/a | No API changes |
| P-10 | State transitions go through the state machine and task pipeline | comply | The change is inside the existing pipeline tasks; no transition changes |
| P-11 | Layering and conventions | comply | Arithmetic in `Notional`, queries on the repository, Lombok builder default, MapStruct ignore |
| P-12 | Jackson 3 only | comply | No new JSON code; the snapshot codec and `LoadedOrders` serialise the new field as they do the others |
| P-13 | Errors and validation follow the framework specs | comply | A negative notional is a pipeline fault (`TaskExecutionException`), handled by the existing fault path |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC has a test above; the equivalence test and the unit tests are written before the tasks change |
| P-15 | Observability | comply | `oms.event_log.inconsistent` covers the new check and its WARN line names the order and both values |
| P-16 | Security | n/a | No authentication, authorization or secret involved |
| P-17 | Simplicity and dependencies | comply | One column, one helper class, no dependency, no schema version step (D2) |
| P-18 | Modules build standalone | comply | Only oms-core changes; `./gradlew check` is its verify command |
| P-19 | Documentation follows behaviour | comply | The pages below are updated |

## Knowledge Base Updates

- `oms-knowledge-base/domain/model/order.md` — the `notional` field.
- `oms-knowledge-base/domain/model/order-quantities.md` and
  `domain/concepts/order-quantity-calculations.md` — `avgPx` is the running notional divided by
  `cumQty`; what a fill, bust and correction do to it, on the order and on its client order.
- `oms-knowledge-base/capabilities/execution-processing.md` — a fill no longer sums executions.
- `oms-knowledge-base/capabilities/event-sourcing-and-replay.md` and
  `capabilities/functional-requirements/FR-052-reconcile-event-log.md` — the reconciler's notional
  check.
- `oms-knowledge-base/architecture/concepts/state-store.md` — an added field needs no schema
  version; how replay completes a snapshot from before the notional; the rollback note.
- `oms-knowledge-base/log.md` — R-20 closed.
