# Verification — SPEC-0189: Index orders by parent order id

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

All tests ran and passed in the verify run of 2026-12-30 (evidence/oms-core-1.log; reports in `oms-core/build/test-results/`).

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Valid partial index after the migration | `ParentOrderIndexIntegrationTest#migratedDatabaseHasTheIndex`: exactly one valid index on the column, compared by its full definition | PASS |
| AC-2 | Filled database migrates, orders unchanged | `ParentOrderIndexIntegrationTest#existingOrdersKeepTheirValuesAndRollbackDropsTheIndex`: 1,000 client and market orders, every column compared before and after | PASS |
| AC-3 | Every query by parent order uses the index | `ParentOrderIndexIntegrationTest#everyQueryByParentUsesTheIndex`: the SQL that Hibernate sends for all seven queries, on 100,000 analysed orders with default planner settings. Without the changelog it failed with a sequential scan | PASS |
| AC-4 | Built concurrently, outside a transaction | `ParentOrderIndexChangelogTest#buildsConcurrentlyOutsideATransaction`; also `ParentOrderIndexIntegrationTest#theBuildOutwaitsAnOpenTransactionWithoutBlockingWrites`, which writes to `orders` while the build waits | PASS |
| AC-5 | Rollback removes the index | Same test as AC-2: the rollback succeeds, the index is gone, the orders are unchanged | PASS |

## Goal Assessment

The goal is met. It asks that the query plans on a filled table use the index for every query in finding 2 of the review.
Finding 2 names six queries; all six are covered, and `findByParentOrderId` too. The index is partial and built
concurrently, as asked.

- **Not measured:** how much faster placements get. The proposal leaves load measurements to SPEC-0144.
- **Accepted limit:** a transaction that stays open for more than 2 minutes still fails the start. The next start removes
  the invalid index and builds it again.
- **PostgreSQL version:** the tests run on 16 and the stack on 18. The acceptance review ran the changeset's SQL by hand
  on 18.7, and the three query forms it tried used the index.

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract involved |
| P-02 | Specification before code, generated models only | N/A | No API or message change |
| P-03 | Never edit generated code | PASS | No generated code touched |
| P-04 | Contracts evolve compatibly | N/A | No contract change |
| P-05 | Every state change is recorded in the event log | N/A | No state change |
| P-06 | Kafka only through the transactional outbox | N/A | No publishing |
| P-07 | Schema changes through new Liquibase changesets | PASS | New changelog 037, included last; no applied changelog edited; `LiquibaseMigrationIntegrationTest` passes |
| P-08 | Concurrency and idempotency are explicit | PASS | Locking and version checks are unchanged |
| P-09 | Commands and queries stay separate | PASS | No code path changed |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No transition |
| P-11 | Layering and conventions | PASS | Follows changelog 030 and its test |
| P-12 | Jackson 3 only | PASS | The test reads the plans with `tools.jackson` |
| P-13 | Errors and validation follow the framework specs | N/A | No new error or validation |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Each AC has a test, and each test failed before the changelog existed |
| P-15 | Observability | N/A | No new flow; Liquibase logs the changeset |
| P-16 | Security | N/A | No input, secret or access rule involved |
| P-17 | Simplicity and dependencies | PASS | One changelog, no dependency |
| P-18 | Modules build standalone | PASS | oms-core passes `./gradlew check` on its own |
| P-19 | Documentation follows behaviour | PASS | Order page and transactions page updated |

## Reviews

| Review | Ran | Findings |
|---|---|---|
| code-review | yes | 1 |
| security-review | n/a: no security-relevant path is changed | 0 |
| acceptance-review | yes | 2 |

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | code-review | A fixed lock limit of 2 minutes gave the replica a limit it does not have, and shortened a longer one on the primary | fixed | The changeset only raises the limit. `theLockLimitIsOnlyRaised` failed for "no limit" and "5 min" before the fix; design D2 records the change |
| F-2 | acceptance-review | The transactions page did not list changelog 037 in `sources` | fixed | Source added |
| F-3 | acceptance-review | The review report said "done" while the ticket was at verify | rejected | True once this ticket closes, on the same day |

## Automated Evidence

`evidence/last-run.json`, 2026-12-30 18:27 UTC, result pass, policy check without errors or warnings. oms-core ran from
17:57 UTC and is reused, unchanged. oms-knowledge-base ran again, because a commit of other work (`03c96e9d`) had changed
its CI page meanwhile.

| Module | Command | Exit | Result |
|---|---|---|---|
| oms-core | `./gradlew check` | 0 | 29 min; 1,516 unit and 734 integration tests, 0 failures, 5 skipped |
| oms-knowledge-base | okf-check, its tests, reference check, docs-check, its tests | 0 | 0 errors |

The 5 skipped tests are the load, profile and throughput runners, which run only on request.

## Follow-ups

None.

## Verdict

Verdict: GOAL MET
