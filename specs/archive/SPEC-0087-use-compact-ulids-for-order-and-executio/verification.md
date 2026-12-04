# Verification — SPEC-0087: Use compact ULIDs for order and execution ids

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | A create without an id gets a ULID across the response, `orders`, `order_events` and the outbox message | `OrderIdFormatIntegrationTest#createAssignsUlidOrderId`: REST create, pattern on `$.id`, the order row, every event row, and the outbox-published `OrderMessage` id and key. Also `AssignOrderIdTaskTest#assignsUlidWhenMissing` (evidence/oms-core-*.log) | PASS |
| AC-2 | A placed market child gets a ULID; parent and root are the client | `OrderIdFormatIntegrationTest#placedMarketOrderGetsUlidId`, `BuildMarketOrderTaskTest#marketOrderIdIsUlid` | PASS |
| AC-3 | A later id sorts after an earlier one; the encoded time is within 5 s of creation | `OrderIdsTest#idsSortInCreationOrder` (1,000 ids), `OrderIdFormatIntegrationTest#laterOrderSortsAfterEarlier` (against `transactTime`) | PASS |
| AC-4 | 8 × 10,000 concurrent ids are distinct and well-formed | `OrderIdsTest#concurrentIdsAreDistinct` | PASS |
| AC-5 | Simulator execIds are ULIDs, free of the order id, distinct per fill | `ExchangeEngineTest#threeSlices_sendsThreeFillsWithDistinctExecIds`, `ExecIdsTest#deterministicPerOrderAndFill`, `ExchangeSimulatorKafkaIntegrationTest#unackOrder_producesAckThenSingleFill` (real order id, `assertFalse(contains(orderId))`) (evidence/oms-exchange-simulator-*.log) | PASS |
| AC-6 | A legacy `ORD-<uuid>` order: accept, fill, cancel request and query all work, and the id is unchanged | `OrderIdFormatIntegrationTest#legacyOrderIdKeepsWorking` | PASS |
| AC-7 | A supplied `orderId` is kept | `OrderIdFormatIntegrationTest#suppliedOrderIdIsKept`, `AssignOrderIdTaskTest#skipsWhenOrderIdPresent` | PASS |

All named tests ran in the latest `spec verify` (`./gradlew check` per module) with 0 failures, 0
errors and 0 skipped in `build/test-results/test/`.

## Goal Assessment

The goal: order and execution ids are long and inconsistently named (`ORD-`); use a more compact,
UUID-like ULID.

- **Order ids.** New ids, for both client and market child orders, are bare 26-character ULIDs.
  They used to be 40-character `ORD-<uuid>`. They also sort by creation time.
- **Execution ids.** The simulator's execIds are 26-character ULIDs that no longer repeat the order
  id. They used to be about 43 characters, `<orderId>-F<n>`.
- **Naming.** The `ORD-` prefix is gone from every new id.

Left out on purpose, as the approved proposal states:

- Legacy rows keep their `ORD-` ids. There is no migration of the append-only log.
- Real venues' execIds are kept as sent.
- The `BIGINT` surrogate keys are unchanged.

Some knowledge-base examples (the 2026-11-07 assessment, `target-architecture.md`, `testing.md`)
still show illustrative `ORD-…` ids. They are examples and fixtures and do not state the format. No
material gap remains.

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract file changed |
| P-02 | Specification before code, generated models only | N/A | No API or message shape change. Ids are already strings |
| P-03 | Never edit generated code | PASS | Diff touches only hand-written sources, tests, build.gradle and docs |
| P-04 | Contracts evolve compatibly | PASS | No schema change. Legacy ids still accepted (AC-6) |
| P-05 | Every state change is recorded in the event log | PASS | Unchanged path. AC-1 asserts every `order_events` row carries the id |
| P-06 | Kafka only through the transactional outbox | PASS | No publishing change. The simulator is a venue producer, unchanged apart from the id value |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change. `VARCHAR(255)` holds 26 characters |
| P-08 | Concurrency and idempotency are explicit | PASS | Generator is thread-safe (AC-4). Simulator execIds stay deterministic (`ExecIdsTest`), so `(orderId, execId)` dedup still holds |
| P-09 | Commands and queries stay separate | PASS | Query API untouched. AC-6 reads through it |
| P-10 | State transitions go through the state machine and task pipeline | PASS | Ids are still assigned inside `AssignOrderIdTask` and `BuildMarketOrderTask` |
| P-11 | Layering and conventions | PASS | `OrderIds` in `org.example.common.util`. `ExecIds` package-private in the simulator's `engine` |
| P-12 | Jackson 3 only | N/A | No serialization code |
| P-13 | Errors and validation follow the framework specs | N/A | No validation or error change |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Each slice went red then green. Every AC is mapped above |
| P-15 | Observability | PASS | Existing log lines keep `orderId` and `execId`. No `System.out` |
| P-16 | Security | PASS | `SecureRandom` entropy. No secrets |
| P-17 | Simplicity and dependencies | PASS | R10 warning on `oms-exchange-simulator/build.gradle`: the same `ulid-java:0.2.0` as oms-core, justified in design D4 |
| P-18 | Modules build standalone | PASS | `./gradlew check` passes in oms-core and in oms-exchange-simulator separately |
| P-19 | Documentation follows behaviour | PASS | `domain/model/order.md` and `domain/model/execution.md` updated. okf-check: 0 errors |

## Independent Review

The spec-reviewer agent gave the verdict **MET**: all ACs proven, all policies PASS or N/A. Its
findings, all minor:

1. **The outbox assertion in `createAssignsUlidOrderId` was racy.** `OutboxRelay` deletes rows
   after Kafka acknowledges them. **Fixed:** the test now asserts on the published `OrderMessage`
   (id and key) through `awaitOrderRecord`, re-run green.
2. **verification.md unfilled and T-10 unticked.** These were in progress. **Fixed** by this
   document and T-10.
3. **Stale comment in `oms-ui/frontend/src/components/IdCell.tsx`** ("exec id is its order id plus
   -F1"). oms-ui is outside this ticket's modules, and the behaviour is still right for ULIDs.
   **Follow-up.**
4. **Imprecise wording: "the order's transactTime".** The time actually comes from the new-order
   (UNACK) message that created the `SimOrder`. **Fixed** in `SimOrder`, `ExecIds` and
   `execution.md`.
5. **Determinism across restarts depends on the redelivered UNACK message having the same
   transactTime** (speculative). That holds for a redelivered Kafka record, and the reviewer found
   no path that republishes UNACK with another time. **Accepted** and noted as a follow-up option.

## Automated Evidence

`evidence/last-run.json`, from the final `spec verify` after the review fixes:

- Policy check: PASS, with one warning, R10/P-17, explained above.
- oms-core: `gradlew check` exit 0 (`evidence/oms-core-1.log`).
- oms-exchange-simulator: `gradlew check` exit 0 (`evidence/oms-exchange-simulator-1.log`).
- Result: `verify: PASS`.

## Follow-ups

- Update the `IdCell.tsx` comment in oms-ui. Truncating the start and keeping the end visible still
  suits ULIDs, whose random part is at the end.
- Optional: derive the execId's time part from the order id instead of the message's
  `transactTime`, to remove the remaining dependency described in review finding 5.
- Optional: refresh illustrative `ORD-…` examples in the older knowledge-base pages.

## Verdict

Verdict: GOAL MET
