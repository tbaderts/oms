# Verification — SPEC-0191: Publish order executions without a projection table

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

All tests below ran and passed in the `spec verify` run (`evidence/oms-core-1.log`, reports in
`oms-core/build/test-results/integrationTest`).

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | A fill, bust, whack and correction each publish one unchanged `OrderExecution` | `OrderExecutionPublicationIntegrationTest#bustWhackAndCorrection_publishOneOrderExecutionEach` (key and every field; it passed on the old code first), `#fillsOverRestAndKafka_publishOneOrderExecutionEach` | PASS |
| AC-2 | A rolled-back fill leaves no message | `OrderExecutionStagingIntegrationTest#failureAfterStaging_rollsBackTheFill`: outbox and topic have none; order, events and executions unchanged | PASS |
| AC-3 | A repeated `execId` stages nothing | `OrderExecutionPublicationIntegrationTest#refusedFills_publishNothing` | PASS |
| AC-4 | Table and sequence gone from both databases, not published, other rows unchanged | `ProjectionTableRemovalIntegrationTest#upgradeRemovesTheTableFromBothDatabases`; replica behind, new, read by someone or rolled back: the other tests of the class | PASS |
| AC-5 | A new filled order is found on the query service | `QueryServiceReplicaIntegrationTest#archivedOrderStaysReadableOnQueryService`: order search and `/executions/search` | PASS |
| AC-6 | Archiving still works | `RetentionJobIntegrationTest#archivesAnOrderClosedBeyondRetention` | PASS |
| AC-7 | Both removed endpoints answer 404 | `OperatorAccessIntegrationTest#projectionEndpointsAreGone`, with `oms-ops` | PASS |

## Goal Assessment

The goal is met. The projection is only the message for downstream systems such as booking: it is published as before and
no longer stored, queried or replicated. Orders and executions are queried and replicated as before.

- **Not covered by a test:** the manual step for a rollback when the replica missed the upgrade altogether (F-7).
- **Not run:** the PowerShell scripts in `oms-core/scripts`, because `pwsh` is not installed. The edits remove the table,
  endpoint and panel from them.
- The upgrade needs all instances of oms-core stopped (D6).

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | PASS |  |
| P-02 | Specification before code, generated models only | PASS |  |
| P-03 | Never edit generated code | PASS |  |
| P-04 | Contracts evolve compatibly | PASS | BREAKING, version 4.0.0; no known consumer |
| P-05 | Every state change is recorded in the event log | PASS | Appending is unchanged |
| P-06 | Kafka only through the transactional outbox | PASS |  |
| P-07 | Schema changes through new Liquibase changesets | PASS | New changelog 038; no applied one edited |
| P-08 | Concurrency and idempotency are explicit | PASS | Locks, version check and unique keys unchanged |
| P-09 | Commands and queries stay separate | PASS |  |
| P-10 | State transitions go through the state machine and task pipeline | PASS | One task replaced in the same place |
| P-11 | Layering and conventions | PASS |  |
| P-12 | Jackson 3 only | N/A | No JSON handling |
| P-13 | Errors and validation follow the framework specs | PASS | Removed paths give the standard 404 |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | New tests were red first, except the AC-1 test, which had to be green on the old code |
| P-15 | Observability | PASS | Panel and metric removed together; the replica's drop or its reason to wait is logged |
| P-16 | Security | PASS | Rules unchanged, one operator endpoint less |
| P-17 | Simplicity and dependencies | PASS | About 990 lines of main code and contract removed, no dependency added |
| P-18 | Modules build standalone | PASS | All consumer modules verified |
| P-19 | Documentation follows behaviour | PASS | okf-check and docs-check without errors |

## Reviews

<!-- They run on the finished diff, before the full `spec verify` run. Findings = the number of rows
     with that source in the second table; 0 states that the review found nothing. -->

| Review | Ran | Findings |
|---|---|---|
| code-review | yes (three rounds, level medium; rounds two and three on the fixes) | 7 |
| security-review | yes | 0 |
| acceptance-review | yes | 4 |

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | code-review | After a rollback, a replica that had kept the table still holds old rows. They clash with the primary's new ids and stop replication | fixed | Changeset `038-empty-…-on-rollback` truncates the table on a rollback. Test `aRollbackEmptiesATableTheReplicaHasKept`, red before |
| F-2 | code-review | A reader of the table on the replica holds up oms-core's start without a limit | fixed | `lock_timeout` of 5 s for the drop, then the table stays. Test `aReaderOfTheTableDoesNotHoldUpTheStart`, red before |
| F-3 | code-review | After the primary's clock was set back, a replica that is behind can be taken for caught up | fixed | Waits for exactly its own marker, and this instance's heartbeat starts after the drop attempt. Test `aReplicaThatIsBehindKeepsTheTableUntilItHasCaughtUp`, red before |
| F-4 | code-review | A reader of the table keeps a replica without a subscription from being subscribed | fixed | Subscribes first, drops afterwards. Same test as F-2, case `subscribed = false`, red before |
| F-5 | code-review | The rollback guide in `reference-data.md` still allows rolling back only the primary | fixed | The page now says to roll back the replica first and links to the steps |
| F-6 | code-review | Three tests do not wait for the initial copy of all tables and could fail on a slow machine | fixed | `awaitInitialCopy()` in each of them |
| F-7 | code-review | A replica that missed the upgrade altogether has nothing to roll back, so its rows are not emptied | fixed | The rollback steps say to check that the table is empty before the primary is rolled back, and to truncate it if not. By hand, not tested |
| F-8 | acceptance-review | The test for AC-2 reads the topic but not the outbox | fixed | It now also asserts that the outbox holds no `OrderExecution` of the failed fill |
| F-9 | acceptance-review | The changelog in design.md lacks what the code review added | fixed | Block and rollback paragraph updated |
| F-10 | acceptance-review | "Never truncate the replica's tables" contradicts the new rollback step | fixed | The warning says history tables, the step names the one table |
| F-11 | acceptance-review | The 5 s lock limit also applies on the primary, which is not described | fixed | Changelog comment and knowledge base say that the start fails and the next one goes on |

## Automated Evidence

`evidence/last-run.json`: PASS. Policy check without errors or warnings.

| Module | Result |
|---|---|
| oms-contracts | pass |
| oms-core | pass: 1,516 unit and 723 integration tests, no failure, 5 skipped |
| oms-streaming-service | pass on the second run: 195 tests, no failure |
| oms-exchange-simulator, oms-price-service | pass |
| oms-knowledge-base (okf-check, its tests, reference and docs checks) | pass |

In the first run the streaming service's test JVM crashed (SIGSEGV in `libjvm.so`, `generate_class_cast_message`, while a Kafka
producer closed its metrics). No test had failed, and the ticket changes nothing in that module.

## Follow-ups

- If the JVM crash comes back: check the JDK (25.0.5.1) and `enable.metrics.push` of the Kafka clients in the tests.
- SPEC-0190 cleans up the names on the messages.

## Verdict

Verdict: GOAL MET
