# Verification — SPEC-0182: Sync tradable instruments with the price service

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | The whole listing with its time; 404 on the seed; no provider request | `PriceServiceApiTest#listingIsServedAfterADownload`, `InstrumentListingSeedApiTest#seedIsNotAListing`, `InstrumentCatalogTest#listingHasEveryInstrumentAndTheDownloadTime` (evidence/oms-price-service-1.log) | PASS |
| AC-2 | A new listed symbol is tradable | `InstrumentSyncIntegrationTest#newSymbolBecomesTradable`: refused before; then the row, the query API and a create answered 201 (evidence/oms-core-1.log) | PASS |
| AC-3 | A delisted symbol is refused, its row and open orders are kept | `InstrumentSyncIntegrationTest#delistedSymbolIsRefused` (evidence/oms-core-1.log) | PASS |
| AC-4 | Listed again: active, with the new name | `InstrumentSyncIntegrationTest#relistedSymbolIsActiveWithTheNewName` (evidence/oms-core-1.log) | PASS |
| AC-5 | An operator's decisions are kept | `InstrumentSyncIntegrationTest#operatorDecisionsAreKept` (evidence/oms-core-1.log) | PASS |
| AC-6 | No usable answer changes nothing, the next run tries again | `InstrumentListingClientTest`, `InstrumentSyncIntegrationTest#noAnswerChangesNothing`, `#databaseErrorChangesNothing` (evidence/oms-core-1.log) | PASS |
| AC-7 | More than 10 % or an empty listing is refused | `InstrumentSyncIntegrationTest#tooManyDelistingsAreRefused`, `#limitIsInclusive`, `#emptyListingIsRefused` (evidence/oms-core-1.log) | PASS |
| AC-8 | The same listing writes no row; only the leader runs | `InstrumentSyncIntegrationTest#sameListingWritesNoRow` (compares `xmin`), `InstrumentSyncTest#onlyTheLeaderRuns` (leadership mocked) (evidence/oms-core-1.log) | PASS |
| AC-9 | The replica follows within 10 s, new and upgraded | `InstrumentReplicationIntegrationTest#newInstallation`, `#upgradedInstallation` (evidence/oms-core-1.log) | PASS |
| AC-10 | 14,570 rows in under 15 s, no change in under 5 s | `InstrumentSyncIntegrationTest#fullListingIsFast` (evidence/oms-core-1.log) | PASS |
| AC-11 | The knowledge base describes it, TD-18 is no open debt | okf-check and docs-check: 0 errors; pages read in the acceptance review (evidence/oms-knowledge-base-*.log) | PASS |
| AC-12 | Both metrics are on OMS Overview | `DashboardMetricCoverageTest#everyRegisteredMetricIsOnADashboard`, `GrafanaDashboardsTest#everyOmsMetricInTheDashboardsExists`; panels 125 and 126 read (evidence/oms-core-1.log) | PASS |
| AC-13 | A listing older than the maximum age is not applied | `InstrumentSyncIntegrationTest#oldListingIsRefused` (both sides of the limit), `InstrumentSyncTest#maximumAgeMustBePositive` (evidence/oms-core-1.log) | PASS |
| AC-14 | An operator's instrument survives the upgrade | `InstrumentSyncMigrationIntegrationTest#onlyListedSymbolsAreMarked`, `InstrumentSyncIntegrationTest#operatorDecisionsAreKept` (evidence/oms-core-1.log) | PASS |
| AC-15 | Rollback reactivates; a second upgrade works on both databases | `InstrumentSyncMigrationIntegrationTest#rollbackReactivates`, `InstrumentReplicationIntegrationTest#upgradeAfterRollbackOfBoth`, `#upgradeAfterRollbackOfThePrimary`. Known limit: F-14 (evidence/oms-core-1.log) | PASS |

## Goal Assessment

The goal is met: oms-core's tradable instruments follow the price service's listing without a release. A newly listed
symbol can be traded within an hour of the download, and a new order for a delisted one is refused by the OMS.

Left out, or known limits:
- **Orders that exist when their symbol is delisted** are not cancelled, and a client order can still be placed. It then
  fails at the venue. The proposal puts this out of scope, and it was approved.
- **No run against the real provider.** The local stack has no provider key, so the tests use the 14,570 rows of
  changelog 029. Two instances with a real leader election were not run either.
- **AC-15 has one gap (F-14):** a manual change to instruments between a rollback and the second upgrade does not reach a
  replica whose subscription was not refreshed in between. The reference data page has the repair.
- **After a rollback and a second upgrade,** symbols that the sync had added stay active when they are delisted, until an
  operator marks them again. In design.md → Risks.
- **The two PowerShell monitoring scripts were changed but not run:** `pwsh` is not installed on this computer.

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | PASS |  |
| P-02 | Specification before code, generated models only | PASS | T-1 changed the contract first; `InstrumentListing` is generated |
| P-03 | Never edit generated code | PASS |  |
| P-04 | Contracts evolve compatibly | PASS | One new operation and schema, additive; version 1.2.0 |
| P-05 | Every state change is recorded in the event log | N/A | Reference data, no order state change |
| P-06 | Kafka only through the transactional outbox | N/A | No Kafka |
| P-07 | Schema changes through new Liquibase changesets | PASS | New changelog 036; 001 to 035 unchanged; upgrade, rollback and second upgrade tested |
| P-08 | Concurrency and idempotency are explicit | PASS | Leader only, one idempotent transaction; an advisory lock for the start of several instances |
| P-09 | Commands and queries stay separate | PASS | `CommandQuerySeparationArchitectureTest` passes; the sync is off in the query profile |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No order state transition |
| P-11 | Layering and conventions | PASS | `LayeringArchitectureTest` passes |
| P-12 | Jackson 3 only | PASS |  |
| P-13 | Errors and validation follow the framework specs | PASS | 404 as Problem+JSON; the text of `instrument-known` is unchanged |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | The tests of the review fixes were seen failing first |
| P-15 | Observability | PASS | Two metrics, two panels, a log line per outcome. No alert, which is out of scope |
| P-16 | Security | PASS | No secret; public data; bound parameters |
| P-17 | Simplicity and dependencies | PASS | No new dependency |
| P-18 | Modules build standalone | PASS | Contracts consumers verified; oms-ui tested in T-1 |
| P-19 | Documentation follows behaviour | PASS | Pages of design.md → Knowledge Base Updates, plus `ui/order-entry.md` (F-17) |

## Reviews

<!-- They run on the finished diff, before the full `spec verify` run. Findings = the number of rows
     with that source in the second table; 0 states that the review found nothing. -->

| Review | Ran | Findings |
|---|---|---|
| code-review | yes (two rounds: 5 and 3) | 8 |
| security-review | n/a: no security-relevant path is changed | 0 |
| acceptance-review | yes (two rounds: 6 and 6) | 12 |

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | code-review | A listing of any age is applied as current: an old `instruments.csv` in the price service's volume deactivates symbols listed since | fixed | The listing is refused as `STALE` when older than `max-listing-age` (seven days): `InstrumentSyncIntegrationTest#oldListingIsRefused`. The acceptance review reported F-1 to F-5 too |
| F-2 | code-review | The 036 backfill marks rows that an operator added by SQL as listed, so the first sync deactivates them | fixed | 036 marks only the symbols of 029's file: `InstrumentSyncMigrationIntegrationTest#onlyListedSymbolsAreMarked` |
| F-3 | code-review | After a rollback of both databases and a second upgrade, the replica is emptied and not copied again, because the subscription still knows the table | fixed | `ReplicaSchema` empties the table, and only when the subscription does not know it: `InstrumentReplicationIntegrationTest#upgradeAfterRollbackOfBoth` |
| F-4 | code-review | A rollback of 036 leaves the instruments that the sync deactivated inactive for good | fixed | The rollback reactivates them first: `InstrumentSyncMigrationIntegrationTest#rollbackReactivates` |
| F-5 | code-review | `lgtm-smoke-test.ps1` and `dashboard-panel-check.ps1` fail on the listing age panel when no listing was ever applied | fixed | Both scripts allow it to be empty. Not run: `pwsh` is not installed here |
| F-6 | acceptance-review | After a rollback of the primary alone and a second upgrade, the copy to the replica fails on its old rows for good, and its instruments freeze | fixed | As F-3: `InstrumentReplicationIntegrationTest#upgradeAfterRollbackOfThePrimary` |
| F-7 | acceptance-review | Pages that still miss the sync: the model index, transaction handling, the scheduler actor and its index, the C4 arrow, two SVGs | fixed | Pages and both SVGs corrected; the SVGs were rendered and looked at |
| F-8 | acceptance-review | The reference data page does not say how to keep an instrument tradable after the sync deactivated it | fixed | The page names the three columns to set |
| F-9 | acceptance-review | A null entry or a NUL character in the listing makes every run fail instead of being skipped | fixed | Such entries are skipped, and a NUL is removed from a name: `InstrumentSyncIntegrationTest#unusableEntriesAreSkipped` |
| F-10 | acceptance-review | A former leader reports its listing age until its next hourly tick | fixed | The gauge asks whether this instance leads: `InstrumentSyncTest#aFormerLeaderReportsNoAge` |
| F-11 | acceptance-review | The design claims at most 21 s for a slow answer; the timeout applies to each read | fixed | The design states the real limit; the risk is accepted there, approved on 2026-12-29 |
| F-12 | code-review | Two instances that start together: the second can empty the replica's table after the first has filled it | fixed | Advisory lock on the replica: `InstrumentReplicationIntegrationTest#twoInstancesStartTogether` |
| F-13 | code-review | Reading the listing age could take the scheduler role and do I/O | fixed | `heldAtLastCheck` instead of `holds`: `InstrumentSyncTest#aFormerLeaderReportsNoAge` |
| F-14 | code-review | Instruments changed by hand between a rollback and the second upgrade stay missing on a replica whose subscription was not refreshed in between | rejected | Real but rare, so accepted: it needs a rollback, a manual change and an unreachable replica. In design.md → Risks; the steps for a new copy are on the reference data page |
| F-15 | acceptance-review | An old version started after the primary's upgrade subscribes without emptying the table; the copy fails for good and no later start repairs it | fixed | Rows visible while a copy is pending are emptied: `InstrumentReplicationIntegrationTest#failedCopyIsRepaired`, seen failing first |
| F-16 | acceptance-review | The reference data page describes the first version of the 036 backfill | fixed | Corrected, in design.md too |
| F-17 | acceptance-review | `ui/order-entry.md` says that the price service lists far more instruments than oms-core accepts | fixed | Reworded |
| F-18 | acceptance-review | The price service README does not name the listing for oms-core, nor `ReferenceDataController` | fixed | Both added |
| F-19 | acceptance-review | `twoInstancesStartTogether` could pass by luck without the lock | fixed | The test holds the lock itself and checks that the second instance waits |
| F-20 | acceptance-review | In profile `dev` Hibernate creates the schema without the sync's columns, so every run would fail | fixed | The sync is off in `application-dev.yml` |

## Automated Evidence

`evidence/last-run.json`: 2026-12-29 10:22 UTC, result **pass**, policy check 0 errors.

| Module | Command | Exit | Time |
|---|---|---|---|
| oms-contracts | `./gradlew check` | 0 | 5 s |
| oms-core | `./gradlew check` | 0 | 2261 s |
| oms-streaming-service | `./gradlew check` | 0 | 15 s |
| oms-exchange-simulator | `./gradlew check` | 0 | 167 s |
| oms-price-service | `./gradlew check` | 0 | 4 s |
| oms-knowledge-base | `node ../tools/okf-check/okf-check.mjs .` | 0 | 3 s |
| oms-knowledge-base | `npm --prefix ../tools/okf-check test` | 0 | 10 s |
| oms-knowledge-base | `node ../tools/okf-check/check-kb-refs.mjs ..` | 0 | 5 s |
| oms-knowledge-base | `node ../tools/docs-check/docs-check.mjs --root ..` | 0 | 2 s |
| oms-knowledge-base | `npm --prefix ../tools/docs-check test` | 0 | 13 s |

2,710 Gradle tests in the five Java modules, 0 failed. Five were skipped: the load runners, which are switched off by
default. The price service's tests were up to date and did not run again.

An earlier run failed. The computer ran out of memory and Docker was stopped, which failed every test after that. Before
that, `PipelineTracingIntegrationTest#noIdLikeMetricTags` failed because of this ticket: it allows four values for a tag
`outcome`, and the sync's runs have seven. The bound for that metric is now its enum.

The working tree also held the archive moves of SPEC-0183 and SPEC-0184, which do not belong to this ticket.

## Follow-ups

<!-- Optional: work discovered but out of scope, filed as new tickets. -->

## Verdict

Verdict: GOAL MET
