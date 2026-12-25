# Tasks — SPEC-0143: Keep a running notional on the order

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

- [x] **T-1** Add `SqlCounter.statements(String regex)`: the number of prepared statements whose SQL matches, since the last `reset()`. If `main` already has the method (SPEC-0142 adds the same one), use it and skip the change (AC-1)
  - files: oms-core/src/test/java/org/example/oms/integration/SqlCounter.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.FillWriteSetIntegrationTest'` passes
- [x] **T-2** Write `NotionalTest` failing (`of` gives the exact product at scale 16; `avgPx` is null at `cumQty` 0 and scale 8 `HALF_EVEN` otherwise) and `RunningNotionalEquivalenceTest#everySequenceGivesTheSummedAvgPx` (1,000 random sequences of fills, busts and corrections with a fixed seed: the running calculation gives the `avgPx` of the sum over the fills in force). Then add `Order.NOTIONAL_SCALE` and the final class `Notional` with `of` and `avgPx` (AC-10)
  - files: oms-core/src/main/java/org/example/common/model/Order.java, oms-core/src/main/java/org/example/oms/service/execution/Notional.java, oms-core/src/test/java/org/example/oms/service/execution/NotionalTest.java, oms-core/src/test/java/org/example/oms/service/execution/RunningNotionalEquivalenceTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.execution.NotionalTest' --tests 'org.example.oms.service.execution.RunningNotionalEquivalenceTest'` passes
- [x] **T-3** Write `NotionalMigrationIntegrationTest#backfillsFromAppliedExecutions` failing, built like `OrderTreeMigrationIntegrationTest`: from the tag `before-order-notional`, seed a market order with applied, busted and corrected fills, a client order with two market orders and an unfilled order. Then add the changelog with the next free number (a `tagDatabase` changeset, then the column and the two backfill updates of the design, with the rollback), include it at the end of `db.changelog-master.yaml`, add the `notional` field to `Order` with its builder default, and `@Mapping(target = "notional", ignore = true)` in `OrderMapper`. Add `notional` to the fields `EventMetadataIntegrationTest` expects at creation (AC-7)
  - files: oms-core/src/main/resources/db/changelog/030-order-notional.yaml, oms-core/src/main/resources/db/changelog/db.changelog-master.yaml, oms-core/src/main/java/org/example/common/model/Order.java, oms-core/src/main/java/org/example/oms/mapper/OrderMapper.java, oms-core/src/test/java/org/example/oms/integration/NotionalMigrationIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/EventMetadataIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.NotionalMigrationIntegrationTest' --tests 'org.example.oms.integration.LiquibaseMigrationIntegrationTest' --tests 'org.example.oms.integration.EventMetadataIntegrationTest'` passes
- [x] **T-4** Write `CalculateOrderQuantitiesTaskTest#notionalIsThePreviousPlusThisFill` and `FillNotionalIntegrationTest#fillsAddToTheRunningNotional` failing (100 at 10.00, 50 at 10.10, 25 at 9.95 give 1,000.00, 1,505.00 and 1,753.75). Then make `CalculateOrderQuantitiesTask` add `Notional.of(lastQty, lastPx)` to `order.getNotional()`, put it in the context as `calculatedNotional` (new on `OrderTaskContext`) and derive `avgPx` with `Notional.avgPx`; `UpdateOrderTask` saves the notional. The task no longer calls `sumNotionalByOrderId`; in the existing unit tests the stubbed sum becomes the order's notional and the expected `avgPx` values stay (AC-2, AC-10)
  - files: oms-core/src/main/java/org/example/oms/service/execution/tasks/CalculateOrderQuantitiesTask.java, oms-core/src/main/java/org/example/oms/service/execution/tasks/UpdateOrderTask.java, oms-core/src/main/java/org/example/oms/model/OrderTaskContext.java, oms-core/src/test/java/org/example/oms/service/execution/tasks/CalculateOrderQuantitiesTaskTest.java, oms-core/src/test/java/org/example/oms/integration/FillNotionalIntegrationTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.execution.tasks.CalculateOrderQuantitiesTaskTest'` and `./gradlew integrationTest --tests 'org.example.oms.integration.FillNotionalIntegrationTest'` pass
- [x] **T-5** Write `ExecutionBustIntegrationTest#bustTakesTheFillsNotionalOff` and `ExecutionCorrectionIntegrationTest#correctionMovesTheNotional` failing. Then make `ApplyExecutionLifecycleTask` take the target's `Notional.of` off `order.getNotional()`, add the correcting one's, save it with the order and derive `avgPx` with `Notional.avgPx`; a result below 0 throws `TaskExecutionException`. The task no longer calls `sumNotionalByOrderId` (AC-3, AC-4, AC-10)
  - files: oms-core/src/main/java/org/example/oms/service/execution/tasks/ApplyExecutionLifecycleTask.java, oms-core/src/test/java/org/example/oms/integration/ExecutionBustIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/ExecutionCorrectionIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.ExecutionBustIntegrationTest' --tests 'org.example.oms.integration.ExecutionCorrectionIntegrationTest'` passes, every existing expected `avgPx` unchanged
- [x] **T-6** Write `ParentEffectsTest#notionalDeltaOfAFillABustAndACorrection`, `OrderTreeRippleIntegrationTest#clientNotionalIsTheSumOfItsMarketOrdersFills` and `ExecutionTreeRippleIntegrationTest#bustAndCorrectionMoveTheClientsNotional` failing. Then give `ParentEffect` a `notionalDelta` (`ParentEffects.of` takes the fill's `lastPx`; for a bust, whack or correction the market order's notional after less before; 0 otherwise), and make `RippleToParentTask` add it to `parent.getNotional()`, save it and derive `avgPx` with `Notional.avgPx`; a result below 0 throws `TaskExecutionException`. Remove `ExecutionRepository` from `RippleToParentTask` (AC-5, AC-10)
  - files: oms-core/src/main/java/org/example/oms/service/tree/ParentEffects.java, oms-core/src/main/java/org/example/oms/service/tree/RippleToParentTask.java, oms-core/src/test/java/org/example/oms/service/tree/ParentEffectsTest.java, oms-core/src/test/java/org/example/oms/integration/OrderTreeRippleIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/ExecutionTreeRippleIntegrationTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.tree.*'` and `./gradlew integrationTest --tests 'org.example.oms.integration.OrderTreeRippleIntegrationTest' --tests 'org.example.oms.integration.ExecutionTreeRippleIntegrationTest'` pass, every existing expected `avgPx` unchanged
- [x] **T-7** Add `FillNotionalIntegrationTest#the201stFillCostsWhatTheSecondCosts` (a standalone market order and a market order under a client order: no statement matching `(?i)\bsum\s*\(` during the 201st fill, and the statements other than `nextval` equal those of the second fill) and `#aRepeatedFillLeavesTheNotional` (notional and version of the market order and of its client order unchanged). Both should pass on the code of T-4 to T-6; a failure names a remaining sum and is fixed in the task that owns it (AC-1, AC-6)
  - files: oms-core/src/test/java/org/example/oms/integration/FillNotionalIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.FillNotionalIntegrationTest'` passes
- [x] **T-8** Write `FillNotionalIntegrationTest#replayEqualsTheStoredNotional` and `#aSnapshotWithoutANotionalReplaysWithItsExecutions` failing (the second removes `notional` from the stored snapshots by SQL, then compares `replay` with the row and `replayAt` an earlier version with the fills in force then). Then add `ExecutionRepository.notionalInForceAt` as the native query of the design, and make `OrderReplayService.replayAt` complete a decoded order that has `cumQty` above 0 and a notional of 0 (AC-8)
  - files: oms-core/src/main/java/org/example/oms/repository/ExecutionRepository.java, oms-core/src/main/java/org/example/oms/service/OrderReplayService.java, oms-core/src/test/java/org/example/oms/integration/FillNotionalIntegrationTest.java, oms-core/src/test/java/org/example/oms/service/OrderReplayServiceTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.OrderReplayServiceTest'` and `./gradlew integrationTest --tests 'org.example.oms.integration.FillNotionalIntegrationTest'` pass
- [x] **T-9** Write `EventLogReconcilerIntegrationTest#findsANotionalThatDiffersFromItsExecutions` failing (an execution's `last_px` changed by SQL, for a market order and for a client order: the order is listed, `oms.event_log.inconsistent` is above 0, the captured WARN line names the order and both values). Then add the notional check to `EventLogReconciler.check`: the row's notional against `sumNotionalByRootOrderId` for a client order and `sumNotionalByOrderId` for any other, the order counted once (AC-9)
  - files: oms-core/src/main/java/org/example/oms/service/reconciliation/EventLogReconciler.java, oms-core/src/test/java/org/example/oms/integration/EventLogReconcilerIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.EventLogReconcilerIntegrationTest'` passes
- [x] **T-10** Update the knowledge base: `domain/model/order.md` (the field), `domain/model/order-quantities.md` and `domain/concepts/order-quantity-calculations.md` (`avgPx` is the running notional over `cumQty`; what a fill, bust and correction do on the order and its client order), `capabilities/execution-processing.md` (a fill no longer sums executions), `capabilities/event-sourcing-and-replay.md` and `FR-052-reconcile-event-log.md` (the notional check), `architecture/concepts/state-store.md` (an added field needs no schema version; how replay completes an older snapshot; after a rollback and a new upgrade the two backfill updates are run again), `log.md` (R-20 closed) (AC-8, AC-9)
  - files: oms-knowledge-base/domain/model/order.md, oms-knowledge-base/domain/model/order-quantities.md, oms-knowledge-base/domain/concepts/order-quantity-calculations.md, oms-knowledge-base/capabilities/execution-processing.md, oms-knowledge-base/capabilities/event-sourcing-and-replay.md, oms-knowledge-base/capabilities/functional-requirements/FR-052-reconcile-event-log.md, oms-knowledge-base/architecture/concepts/state-store.md, oms-knowledge-base/log.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0
- [x] **T-11** Run spec verify (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-9, AC-10)
  - files: none
  - verify: `node specs/tools/spec.mjs verify SPEC-0143` exits 0 (in a worktree: with `--base origin/main`)

## Notes

- This ticket is a pilot ticket of SPEC-0159: it is implemented in its own worktree, once
  SPEC-0159's T-5 has created it. The changelog takes the next free number when the branch is
  rebased; if SPEC-0142 lands first, the file, its changeset ids and its include line are renamed,
  and T-1 is skipped.
- T-2 comes before any task changes, so that the equivalence of both calculations is shown first.
- T-4 to T-6 change one writer each and belong together. Until T-6 is done, a writer that still
  sums does not keep the notional, so a bust followed by a fill can give a wrong `avgPx`. Each
  task's `verify:` names the tests that pass at that point; the whole suite is run after T-6.

### Found while implementing (2026-12-24)

- **Implemented on `main`**, not in a worktree: SPEC-0159 has not created one.
- **The changelog is 031** (`031-order-notional.yaml`, tag `before-031-order-notional`), as SPEC-0142 took 030.
- **T-1 was already done** by SPEC-0142.
- **`MetamodelService` changed, which the design does not name.** `GET /api/metamodel` lists every declared
  field of `Order`, so it would have offered `notional`, and the constant `NOTIONAL_SCALE`, as columns.
  The proposal does not publish the notional, so both are left out
  (`MetamodelServiceTest#orderMetamodelLeavesOutTheRunningNotional`).
- **A negative notional is checked where something is taken off**: in `ApplyExecutionLifecycleTask` and
  `RippleToParentTask` (T-5, T-6). A fill only adds, and its quantity and price are above 0.
- **The tests were written before the code** and run with only the signatures in place: 13 failed. One
  of them, in `NotionalTest`, had a wrong expected value; the other 12 failed for the missing behaviour.
  `CalculateOrderQuantitiesTaskTest` could not compile without the change and was left out of that run.
- **`EventMetadataIntegrationTest` needed no change**: it derives the expected fields from the snapshot.

### After the independent review (2026-12-24)

Verdict met, no blocking finding, six others, all fixed before the full verification:

- **Mixed builds corrupt `avgPx`.** An old instance applies fills without moving the notional. The header
  of changelog 031 and `state-store.md` now say to stop every old instance before upgrading. This corrects the
  design, whose Risks table only covers a rollback.
- **The recovery after a rollback was incomplete.** It now resets the notional first, runs before the
  new build starts, and no longer relies on the reconciler, which only samples.
- **A client order that outlives its archived market orders** would have been reported as inconsistent.
  The reconciler leaves its notional out (`EventLogReconcilerIntegrationTest#aClientWithAnArchivedMarketOrderIsNotReported`).
- **"In no API" was wrong:** an event's `changes` lists the notional, and oms-ui shows it in the order history.
  The design accepts that; the javadoc and `order.md` now say so.
- **`RunningNotionalEquivalenceTest` tested its own arithmetic.** It now drives the three tasks.
- **Legacy fills without an `order_version`** count in replay, as in the backfill
  (`FillNotionalIntegrationTest#aLegacyFillWithoutAVersionCountsInReplay`).

### After the first full verification (2026-12-24)

It failed on 2 of 1,927 tests. Neither was a fault in the main code:

- **`ExecutionLifecycleIntegrationTest#bustedFillIsExcludedFromAvgPx`** reverses a fill with a helper that
  does the task's work by hand. The helper set the quantities but not the notional. It now takes the fill's
  notional off too, as `ApplyExecutionLifecycleTask` does; the expected `avgPx` (172.40) is unchanged (AC-10).
- **`OrderEventIndexIntegrationTest`** (SPEC-0142) depended on the rows other tests had left: on a nearly
  empty partition every index that starts with `order_id` costs the planner the same. It now explains over
  1,000 seeded, analyzed events per partition, in a transaction that is rolled back.
