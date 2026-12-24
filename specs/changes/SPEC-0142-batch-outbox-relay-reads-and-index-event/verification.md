# Verification — SPEC-0142: Batch outbox relay reads and index event versions

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | A lookup by `order_id` and `version` uses the new index in every partition; the old index is gone | `OrderEventIndexIntegrationTest#lookupByOrderIdAndVersionUsesTheIndexInEveryPartition`, `#theRelaysBatchQueriesLookEachKeyUpByIndex` | PASS |
| AC-2 | Reading an order's events in version order needs no sort | `OrderEventIndexIntegrationTest#readingAnOrdersEventsInVersionOrderNeedsNoSort` | PASS |
| AC-3 | A partition created later has the index | `PartitionMaintenanceIntegrationTest#aNewPartitionCarriesTheOrderIdVersionIndex` | PASS |
| AC-4 | One read of events, one of executions, one delete, for 5 and for 50 | `OutboxBatchIntegrationTest#aBatchReadsAndDeletesInThreeStatements` (reads), `OutboxRelayTest#acknowledgedRowsAreDeletedTogetherAndAFailedRowKeepsItsRow` (one delete call) | PASS |
| AC-5 | 300 events cost the same statements as one, and the row's own version is published | `OutboxBatchIntegrationTest#anOrderWithManyEventsCostsTheSameStatements` | PASS |
| AC-6 | A failed send keeps its row and counts one attempt; the others are gone | `OutboxRelayTest#acknowledgedRowsAreDeletedTogetherAndAFailedRowKeepsItsRow` | PASS |
| AC-7 | One key's version 4 is sent before version 5 in a mixed batch | `OutboxRelayTest#aKeysVersionsAreSentInOrderInAMixedBatch` | PASS |
| AC-8 | A pointer with no event fails alone | `PointerOutboxIntegrationTest#aPointerWithNoTargetFailsAndHoldsItsAggregate`, `OutboxBatchIntegrationTest#anUnreadableTargetFailsItsOwnRowsOnly` | PASS |
| AC-9 | The rates before and after are recorded, and after is not lower | `RelayThroughputRecordTest#theRateAfterIsNotLowerThanBefore`, `relay-throughput-2026-12.md` and its six result files | PASS |

**The tests fail without the change.** Before it, 10 unit tests and 6 integration tests failed as intended.
`anUnreadableTargetFailsItsOwnRowsOnly` failed on the first version of the batch query.

## Goal Assessment

Met. A batch costs one read per table and one delete whatever its size, an event is found by an index on
both columns, and the default batch size is the fastest one measured. At the same batch size the relay is
at least twice as fast (1,144 and 1,173 messages per second against 311 and 527); at the new default of 500
it reached 3,507.

Left open, and said in the assessment: batch sizes above 500, and how long other orders wait behind one
busy order tree. The exact speed-up is not known either, because the machine's speed drifted between runs.

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract involved |
| P-02 | Specification before code, generated models only | N/A | No API or model change |
| P-03 | Never edit generated code | N/A | None touched |
| P-04 | Contracts evolve compatibly | N/A | The published records are unchanged |
| P-05 | Every state change is recorded in the event log | PASS | The event log is only read; its index changed |
| P-06 | Kafka only through the transactional outbox | PASS | The relay is still the only publisher |
| P-07 | Schema changes through new Liquibase changesets | PASS | Changelog 030 is new, with a tested rollback; earlier changelogs are untouched |
| P-08 | Concurrency and idempotency are explicit | PASS | Rows are claimed, published and deleted in one transaction as before; order within a key is tested |
| P-09 | Commands and queries stay separate | PASS | Command side only |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No transition or task changed |
| P-11 | Layering and conventions | PASS | Queries in the repositories; the architecture tests pass |
| P-12 | Jackson 3 only | PASS | No new JSON code in `src/main` |
| P-13 | Errors and validation follow the framework specs | PASS | A failing row is classified as before; the batch reading keeps failures to their own rows |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Table above |
| P-15 | Observability | PASS | One WARN when executions must be read one by one; metrics unchanged |
| P-16 | Security | N/A | No endpoint, role or credential involved |
| P-17 | Simplicity and dependencies | PASS | No new dependency. `build.gradle` gained one test input, against the design; see the notes in `tasks.md` |
| P-18 | Modules build standalone | PASS | `./gradlew check` in `oms-core` |
| P-19 | Documentation follows behaviour | PASS | Outbox, order event, event publication, assessment, README and log updated |

## Independent Review

The spec-reviewer agent reviewed the change twice on 2026-12-24.

**First review: not met**, one blocking finding.

| Finding | What was done |
|---|---|
| **Blocking:** one event or execution row that this build cannot read stopped every drain, for all orders | Fixed: events are read as a projection, executions fall back to one read per row. Test added, red on the old query |
| A batch of 500 can delay other orders behind a busy order tree, not measured | Stated in the assessment |
| Single measurement runs prove little | Measured again: five drains per run, median, and the pair at size 100 twice |
| Nothing explained the relay's own queries, or ran changelog 030 and its rollback | Tests added |
| Creating the new index and dropping the old one shared a changeset | Split in two |
| Rows staged with payloads were missing in the delete test | Added |

**Second review: met**, six minor findings, all fixed afterwards: a wrong reason in a comment, "cannot be
read" and "does not exist" mixed up in the knowledge base, a build change missing in the notes, the content
of re-read executions not asserted, a test that could leave the relay stopped, and a repository method
only a test used. These last fixes were not reviewed again.

## Automated Evidence

`spec verify SPEC-0142`, started 2026-12-24 16:47 UTC, finished 17:06 UTC: PASS.

- oms-core: `./gradlew check`, exit 0 after 1,124 s: 1,327 unit tests (4 skipped) and 579 integration
  tests (1 skipped: the measurement harness, which runs only on request), no failure.
- oms-knowledge-base: okf-check, its tests, check-kb-refs, docs-check and its tests, all exit 0.
- Policy check: 0 errors. R10 is about the test input in `build.gradle` (this ticket, in the notes of
  `tasks.md`) and a variable in `docker-compose.yml` (SPEC-0141). The R11 warnings are about the
  restored `openwiki/` pages, not this ticket.

## Follow-ups

- Dead letters are sent one by one in the claiming transaction and may wait 10 s each. Six timeouts in one
  drain reach the 60 s idle-in-transaction limit; the drain then rolls back and publishes its rows again.
- SPEC-0144's load runs can measure how long a message waits in the outbox when one order tree is busy.

## Verdict

Verdict: GOAL MET
