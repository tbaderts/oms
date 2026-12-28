# Verification — SPEC-0173: Keep snapshot rows consistent while paging

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Java results are from the JUnit reports of the modules' own checks, the UI's from its test run.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | An order that leaves between two pages hides no other | `OmsQueryClientTest#aRowThatLeavesBetweenPagesMovesNoOther` | PASS |
| AC-2 | Orders created meanwhile: no id twice, and they arrive live | `OmsQueryClientTest#rowsCreatedMeanwhileAreNotReadTwice`; `KafkaEventStreamProviderTest#anOrderCreatedDuringTheSnapshotArrivesLive` | PASS |
| AC-3 | Changed before and after its page: the last version is shown | `KafkaEventStreamProviderTest#changesBeforeAndAfterItsPageAreBothShown`; `StreamingBlotter.test.tsx` "an order read twice shows its newer version" | PASS |
| AC-4 | Version 4 after 5 changes nothing, 6 is shown, for orders and fills | `rowStore.test.ts` "a row never goes back to an older version", "a row of the same version is ignored", "a row without a version is replaced, and replaces"; `rowId.test.ts` "the version of an order and of a fill"; `StreamingBlotter.test.tsx` "a repeated older event changes nothing in the grid" | PASS |
| AC-5 | The same for fills | `OmsQueryClientTest#fillsStoredMeanwhileMoveNoPage` | PASS |
| AC-6 | The limit and the count stay as they were | `OmsQueryClientTest#fetchOrderSnapshot_stopsAtLimitAndReportsMatching`; `OmsQueryClientTest#aLimitWithinASecondPageAsksTwice`; `OmsQueryClientTest#aFullLastPageIsTheEnd` | PASS |
| AC-7 | An oms-core without the filter: an error, no endless read | `OmsQueryClientTest#anOmsCoreWithoutTheFilterEndsTheSnapshot`; `OmsQueryClientTest#aPageWithoutIdsEndsTheSnapshot` | PASS |
| AC-8 | Both searches give the older, matching, entitled rows and their count | `OrderSpecificationsIntegrationTest#olderThanAnId`; `ExecutionSearchIntegrationTest#olderThanAnId`; `QueryEntitlementIntegrationTest#readingOnByIdStaysWithinTheEntitlement`; `QueryProfileIntegrationTest#readsOnById` | PASS |

## Goal Assessment

A large snapshot now has every matching order once, also when others change while it is read. The service reads on from the last row, so nothing that enters or
leaves moves another row, and the blotter never replaces a row by an older version of it.

The acceptance review found a gap that no criterion named: a search counted its rows in a second statement, so an order that left the filter between the two could end the
read one page early. That was so before the ticket as well. Both searches now read rows and count from the same data (`SearchConsistencyIntegrationTest`, red before
with a count of 2 instead of 3).

**Left out on purpose:** a row that was dropped from the blotter for lack of room is not remembered, so an old event can show it again until its next change (design D5).

**Where the code differs from the design:** the searches run at repeatable read (above). A row created meanwhile can have a lower id than the pages still to come when two
oms-core instances run, since each takes ids in blocks of 50; it is then in a page, and its live event is dropped by its version. The load harness counts its versions up,
because the blotter ignores a version that it already has.

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | PASS | Only `oms-query-api.yml` in oms-contracts changes |
| P-02 | Specification before code, generated models only | PASS | The contract came first; no model changes |
| P-03 | Never edit generated code | N/A | No generated file in the diff |
| P-04 | Contracts evolve compatibly | PASS | One more filter field, 3.6.0; the wrong deployment order ends with a clear error (AC-7) |
| P-05 | Every state change is recorded in the event log | N/A | No order state |
| P-06 | Kafka only through the transactional outbox | N/A | Nothing is published |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change |
| P-08 | Concurrency and idempotency are explicit | PASS | Rows and count of a search see the same data; versions decide in the blotter |
| P-09 | Commands and queries stay separate | PASS | Only the query side, read-only; it works on the hot standby too (`QueryServiceReplicaIntegrationTest`) |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No transition |
| P-11 | Layering and conventions | PASS | Same classes and layers as the other filter fields |
| P-12 | Jackson 3 only | PASS | `tools.jackson` in the client and in the tests |
| P-13 | Errors and validation follow the framework specs | PASS | Search errors are unchanged; the stream ends with an RSocket error |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Every AC has a passing test. The two tests of `KafkaEventStreamProviderTest` passed at once: they guard what the new paging relies on |
| P-15 | Observability | PASS | The snapshot's log lines stay; one ERROR line for an oms-core that is too old |
| P-16 | Security | PASS | The entitlement is part of every page's query (AC-8); ids were in the responses already |
| P-17 | Simplicity and dependencies | PASS | No library; one paging replaces two |
| P-18 | Modules build standalone | PASS | Every module passed its own check |
| P-19 | Documentation follows behaviour | PASS | Five pages, the README of the service and `log.md` |

## Reviews

| Review | Ran | Findings |
|---|---|---|
| code-review | yes | 0 |
| security-review | n/a: no security-relevant path is changed | 0 |
| acceptance-review | yes | 2 |

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | acceptance-review | A full page could be taken for the last one: a search reads its rows and its count with two statements, and an order that left between them lowered the count | fixed | Both searches run at repeatable read; `SearchConsistencyIntegrationTest` failed before for orders and fills. The reviewer confirmed the fix |
| F-2 | acceptance-review | All pages of a snapshot stayed in memory until its end (48 MB for 100,000 rows) | fixed | Paging with `expand` again; the reviewer measured 11 MB, whatever the number of rows |

## Automated Evidence

`evidence/last-run.json`: 2026-12-27 16:31 UTC, result **pass**, policy check 0 errors.

| Module | Command | Exit | Time |
|---|---|---|---|
| oms-contracts | `./gradlew check` | 0 | 5 s |
| oms-core | `./gradlew check` | 0 | 1279 s |
| oms-streaming-service | `./gradlew check` | 0 | 121 s |
| oms-exchange-simulator | `./gradlew check` | 0 | 133 s |
| oms-price-service | `./gradlew check` | 0 | 17 s |
| oms-ui | `npm --prefix frontend test` | 0 | 48 s |
| oms-ui | `npm --prefix frontend run lint` | 0 | 4 s |
| oms-ui | `./gradlew check` | 0 | 28 s |
| oms-knowledge-base | `node ../tools/okf-check/okf-check.mjs .` | 0 | 2 s |
| oms-knowledge-base | `npm --prefix ../tools/okf-check test` | 0 | 4 s |
| oms-knowledge-base | `node ../tools/okf-check/check-kb-refs.mjs ..` | 0 | 2 s |
| oms-knowledge-base | `node ../tools/docs-check/docs-check.mjs --root ..` | 0 | 1 s |
| oms-knowledge-base | `npm --prefix ../tools/docs-check test` | 0 | 5 s |

The modules' reports: oms-core 2,138 tests, none failed (5 skipped: the load and profile runners, which run on request only);
oms-streaming-service 172; oms-ui 586. A first run was cancelled for lack of memory on the laptop, without a failed test; this is the complete second one.

The working tree also held image upgrades in `docker-compose.yml`, which do not belong to this ticket.

## Follow-ups

- None for the code. **When deploying: oms-core first, then the streaming service.** Otherwise a snapshot of more than 500 rows ends with an error.

## Verdict

Verdict: GOAL MET
