# Verification — SPEC-0143: Keep a running notional on the order

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

All tests below ran and passed in the full verification (`evidence/oms-core-1.log`).

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Fill 201 runs no sum over executions and as many statements as fill 2 | `FillNotionalIntegrationTest#the201stFillCostsWhatTheSecondCosts` (standalone order and order under a client order) | PASS |
| AC-2 | Three fills give 1,000.00, 1,505.00 and 1,753.75, and `avgPx` from them | `FillNotionalIntegrationTest#fillsAddToTheRunningNotional`, `CalculateOrderQuantitiesTaskTest#notionalIsThePreviousPlusThisFill` | PASS |
| AC-3 | A bust takes the fill's notional off; 0 once all are busted | `ExecutionBustIntegrationTest#bustTakesTheFillsNotionalOff` | PASS |
| AC-4 | A correction moves 1,000.00 to 804.00 | `ExecutionCorrectionIntegrationTest#correctionMovesTheNotional` | PASS |
| AC-5 | A client order's notional is the sum of its market orders' fills | `OrderTreeRippleIntegrationTest#clientNotionalIsTheSumOfItsMarketOrdersFills`, `ExecutionTreeRippleIntegrationTest#bustAndCorrectionMoveTheClientsNotional`, `ParentEffectsTest#notionalDeltaOfAFillABustAndACorrection` | PASS |
| AC-6 | A repeated fill changes no notional | `FillNotionalIntegrationTest#aRepeatedFillLeavesTheNotional` | PASS |
| AC-7 | The migration backfills existing orders | `NotionalMigrationIntegrationTest#backfillsFromAppliedExecutions` | PASS |
| AC-8 | Replay gives the stored notional | `FillNotionalIntegrationTest#replayEqualsTheStoredNotional`, `#aSnapshotWithoutANotionalReplaysWithItsExecutions`, `#aLegacyFillWithoutAVersionCountsInReplay` | PASS |
| AC-9 | The reconciler reports a notional that differs | `EventLogReconcilerIntegrationTest#findsANotionalThatDiffersFromItsExecutions` | PASS |
| AC-10 | Every expected `avgPx` is unchanged | `RunningNotionalEquivalenceTest#everySequenceGivesTheSummedAvgPx`; the existing suites pass and the diff removes no `avgPx` assertion | PASS |

**The tests fail without the change.** With only the signatures in place, 12 tests failed for the missing
behaviour.

One existing test needed a change in its set-up, not in its expected value: a helper in
`ExecutionLifecycleIntegrationTest` reverses a fill by hand and now takes its notional off too.

## Goal Assessment

Met. Fills, busts and corrections no longer sum executions, for the order or for its client order, so a
fill's number of statements does not grow with the fills before it. `avgPx` keeps its values.

Things to know that the criteria do not say:

- **Old and new instances must not run together.** An old one applies fills without moving the notional, and
  later average prices would be wrong. `state-store.md` gives the upgrade order and the recovery after a rollback.
- **The notional appears in an event's `changes`**, and so in the order history in oms-ui. No API or message
  has it as a field.
- **The gain in time was not measured**, only the statements. SPEC-0144's load runs cover the time.

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract involved |
| P-02 | Specification before code, generated models only | N/A | No API or message model change |
| P-03 | Never edit generated code | N/A | None touched |
| P-04 | Contracts evolve compatibly | N/A | The published records are unchanged |
| P-05 | Every state change is recorded in the event log | PASS | The notional is saved with `cumQty` and is in the event's snapshot; stored snapshots are not rewritten |
| P-06 | Kafka only through the transactional outbox | N/A | Publishing is unchanged |
| P-07 | Schema changes through new Liquibase changesets | PASS | Changelog 031 is new and has a rollback; earlier changelogs are untouched |
| P-08 | Concurrency and idempotency are explicit | PASS | Written under the lock and version check that guard `cumQty`; a repeated fill changes nothing (AC-6) |
| P-09 | Commands and queries stay separate | N/A | No API changes; the metamodel leaves the field out |
| P-10 | State transitions go through the state machine and task pipeline | PASS | The change is inside the existing pipeline tasks; no transition changed |
| P-11 | Layering and conventions | PASS | Arithmetic in `Notional`, queries in the repository; the architecture tests pass |
| P-12 | Jackson 3 only | PASS | The existing Jackson 3 codec carries the field |
| P-13 | Errors and validation follow the framework specs | PASS | A negative notional is a `TaskExecutionException`, handled by the existing fault path |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Table above |
| P-15 | Observability | PASS | The existing inconsistency metric covers the new check, with a WARN line |
| P-16 | Security | N/A | No endpoint, role or credential involved |
| P-17 | Simplicity and dependencies | PASS | One column and one helper class, no new dependency. `MetamodelService` changed, which the design does not name; see `tasks.md` |
| P-18 | Modules build standalone | PASS | `./gradlew check` in `oms-core` |
| P-19 | Documentation follows behaviour | PASS | Order, quantities, execution, replay, FR-052, state store and log updated |

## Independent Review

The spec-reviewer agent reviewed the change on 2026-12-24. **Verdict: met**, no blocking finding, six others,
all fixed:

| Finding | What was done |
|---|---|
| Old and new builds running together corrupt `avgPx` | Upgrade order documented |
| The recovery after a rollback was incomplete | Rewritten: reset first, before the new build starts |
| A client order with archived market orders would be reported as inconsistent | The reconciler leaves its notional out; test added |
| "In no API" was wrong: an event's `changes` lists it | Javadoc and `order.md` corrected |
| The equivalence test checked its own arithmetic | It drives the real tasks |
| Fills without an `order_version` were left out of replay | They count, as in the backfill; test added |

These fixes, and the two test changes made after the first full verification, were not reviewed again.

## Automated Evidence

`node specs/tools/spec.mjs verify SPEC-0143`, finished 2026-12-24 18:16 UTC: **PASS**
(`evidence/last-run.json`).

- `oms-core`: `./gradlew check`, exit 0 after 1,403 s. 1,334 unit tests (4 skipped) and 593 integration
  tests (1 skipped), 0 failures.
- `oms-knowledge-base`: all commands exit 0, reused from the run at 17:26 UTC because nothing there changed.
- Policy check: no errors, no warnings.

The first full run failed on 2 tests, one of them a flaky test of SPEC-0142. Causes and fixes are in `tasks.md`.

## Follow-ups

- SPEC-0144 measures the time of a fill under load.

## Verdict

Verdict: GOAL MET
