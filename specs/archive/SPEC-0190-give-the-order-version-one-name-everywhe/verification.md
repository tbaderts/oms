# Verification — SPEC-0190: Give the order version one name everywhere

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Test classes without a log named are in `evidence/oms-core-1.log`.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Messages carry versions 1 to 4 and the event's id | `PublishedEventSequenceIntegrationTest#lifecyclePublishesVersionsOneToFour` | PASS |
| AC-2 | One event id on the three messages of a fill | `OrderExecutionPublicationIntegrationTest#messagesOfOneFillShareTheEventId` | PASS |
| AC-3 | Event ids follow the commit order of a tree | `OrderVersionTwoInstanceIntegrationTest#eventIdsFollowCommitOrder`, `PooledSequenceIntegrationTest#eachEventDrawsItsOwnId` | PASS |
| AC-4 | Versions of a busted fill | `ExecutionBustIntegrationTest#bustMovesTheOrderVersionOfTheExecution` | PASS |
| AC-5 | Versions of a corrected fill and its correction | `ExecutionCorrectionIntegrationTest#correctionSetsTheVersionsOfBothExecutions` | PASS |
| AC-6 | A stale `expectedOrderVersion` is refused | `ExpectedVersionIntegrationTest#staleVersionIsRefusedOverRest`, `#staleVersionIsRefusedOverKafka`. Both send n - 1; the code compares for equality | PASS |
| AC-7 | Concurrent fills get versions n + 1 and n + 2 | `PublishedEventSequenceIntegrationTest#concurrentFillsPublishEachVersionOnce` | PASS |
| AC-8 | `causationId` is the answered `eventId` | A chain, not one test: `ExchangeSimulatorKafkaIntegrationTest#answersNameTheEventTheyAnswer` (evidence/oms-exchange-simulator-1.log) sends the id, `EventMetadataIntegrationTest#kafkaCommandCarriesHeaderMetadata` stores it unchanged, and AC-1 shows that the id is the event's | PASS |
| AC-9 | An older update changes nothing; a bust replaces its fill's row | `KafkaEventStreamProviderTest#aLateVersionIsNotEmitted`, `#liveFillAtOrBelowTheSnapshotVersionIsNotEmitted` (evidence/oms-streaming-service-1.log); `StreamingBlotter.test.tsx`: "a repeated older event changes nothing in the grid", "a live bust replaces its fill's row and an older fill does not bring it back" (evidence/oms-ui-1.log; run again by name, 2 passed) | PASS |
| AC-10 | No replaced name is left | `version-names.test.mjs`, both tests (evidence/oms-knowledge-base-2.log), `VersionNamesContractTest` (evidence/oms-contracts-1.log), `VersionNamesSchemaIntegrationTest#noColumnHasAnOldName` | PASS |
| AC-11 | A database with orders is refused, unchanged | `OrderVersionNamesMigrationIntegrationTest#refusesADatabaseWithOrders` (five tables), `#refusesAReplicaWithOrders`. Read as: changelog 039 changes nothing. A database older than 038 first gets the changelogs up to 038, as the design says. The tests run the migration, not a whole oms-core | PASS |
| AC-12 | A replay gives each earlier version as it was | `ExecutionCorrectionIntegrationTest#everyEarlierVersionReplaysAsItWas`, `FillNotionalIntegrationTest#aSnapshotWithoutANotionalReplaysWithItsExecutions` | PASS |
| AC-13 | No index on `root_order_id`; the column is filled | `OrderVersionNamesMigrationIntegrationTest#noIndexOnTheRootOrderId`, `PartitionMaintenanceIntegrationTest#aNewPartitionHasNoRootOrderIdIndex`; filled: `ClientOrderIntegrationTest`, `OrderPlaceIntegrationTest`, `OrderEventAppenderTest` | PASS |

## Goal Assessment

The goal is met. An order and its events call their version `version`; whatever refers to an order's version calls it
`orderVersion`; `eventId` is always the id of the order event. No other name for these is left in the contracts, the
database or the code, and a check keeps them out. All consumers in this repository changed with it.

What the requester should know:

- **D11 was decided during implementation, after the design was approved.** `orderVersion` and `eventId` stay nullable in
  the Avro `Execution`, because the venue's `ExecutionCreateCmd` embeds that record and knows neither value. oms-core
  always sets both on the executions topic, but the schema does not guarantee it to consumers.
- **Both databases must be recreated** when this version is deployed, the primary and the replica.
- **A client that still sends `expectedVersion` loses its check without an error.**
- **Not checked:** the `*.ps1` scripts, because PowerShell is not installed here. The cost of one more sequence call per
  event was not measured under load.

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | PASS | |
| P-02 | Specification before code, generated models only | PASS | |
| P-03 | Never edit generated code | PASS | |
| P-04 | Contracts evolve compatibly | EXCEPTION | As declared in the approved design: once, for this ticket. Both APIs have a new major version; the new baselines enforce the rule from here on |
| P-05 | Every state change is recorded in the event log | PASS | |
| P-06 | Kafka only through the transactional outbox | PASS | |
| P-07 | Schema changes through new Liquibase changesets | PASS | New changelog 039; 001 to 038 are unchanged |
| P-08 | Concurrency and idempotency are explicit | PASS | The unique key and the locks are the same under the new column names; the policy text says `version` |
| P-09 | Commands and queries stay separate | PASS | |
| P-10 | State transitions go through the state machine and task pipeline | PASS | |
| P-11 | Layering and conventions | PASS | |
| P-12 | Jackson 3 only | PASS | |
| P-13 | Errors and validation follow the framework specs | PASS | |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | AC-8 is proven by a chain of tests |
| P-15 | Observability | PASS | Log lines and the dead-letter document use the new names; metrics keep theirs |
| P-16 | Security | PASS | No access rule changed; the security review found nothing |
| P-17 | Simplicity and dependencies | PASS | No dependency or build file changed |
| P-18 | Modules build standalone | PASS | |
| P-19 | Documentation follows behaviour | PASS | All pages listed in the design are changed, with ADR-009 and a log entry |

## Reviews

<!-- They run on the finished diff, before the full `spec verify` run. Findings = the number of rows
     with that source in the second table; 0 states that the review found nothing. -->

| Review | Ran | Findings |
|---|---|---|
| code-review | yes | 1 |
| security-review | yes | 0 |
| acceptance-review | yes | 4 |

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | code-review | Clearing only the primary lets it pass changelog 039 while the replica refuses; the first new order then stops replication | fixed | In the reset instructions (`infrastructure/local-docker-stack.md`): both volumes must go, and what happens otherwise. The behaviour itself is the approved design (Data & Persistence, *Replica*): the replica refuses, logs the reason and archiving refuses. No code changed |
| F-2 | acceptance-review | AC-10: two comments in oms-core still called the event's `command` `transaction`, and the check could not see it | fixed | The check now finds the uses of `transaction` as a field, with three planted cases. It failed on exactly the two comments before they were corrected |
| F-3 | acceptance-review | The refusal says "Nothing was changed", which is untrue for a database older than changelog 038: the earlier changelogs run first | fixed | The message now says "This change was not applied". AC-11 is read as: 039 stops before it changes anything |
| F-4 | acceptance-review | FR-076 still said "event version" | fixed | It says `version` |
| F-5 | acceptance-review | The design did not mention the new public constructor of `ReplicaSchema`, which only tests use | fixed | Added to design D9. The tests are in another package, so it stays public |

The first full `spec verify` run failed in `HeldKeyIntegrationTest` (2 of 736 integration tests of oms-core). It was a race
in the test, older than this ticket: it asserted the final holds while the old one was still being released, stopped, and
left its record to be dead-lettered inside the next test. The test now waits for the final holds. No main source changed.

## Automated Evidence

`evidence/last-run.json`, 2026-12-31 12:18 UTC: **pass**; policy check without errors or warnings. Modules marked *reused*
passed in the run before, the same day, and had not changed since.

| Module | Commands | Result |
|---|---|---|
| oms-core | `./gradlew check` (unit and integration tests) | exit 0 |
| oms-knowledge-base | okf-check and its tests, check-kb-refs, docs-check and its tests | exit 0 |
| oms-contracts, oms-streaming-service, oms-exchange-simulator, oms-price-service | `./gradlew check` | exit 0 (reused) |
| oms-ui | tests, lint, `./gradlew check` | exit 0 (reused) |
| mission-control | type check, tests | exit 0 (reused) |
| spec-tooling | its tests, the hook tests, the CI status tests | exit 0 (reused) |

## Follow-ups

None.

## Verdict

Verdict: GOAL MET
