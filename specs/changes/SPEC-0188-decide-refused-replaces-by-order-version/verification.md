# Verification — SPEC-0188: Decide refused replaces by order version

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

All tests ran and passed in the verify run of 2026-12-30 (evidence/oms-core-1.log; reports in `oms-core/build/test-results/`).

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Refusal with a lower event id on another instance: price kept | `ClientReplaceTwoInstanceIntegrationTest#refusalWithLowerEventIdKeepsClientPrice`: continues only when the refusal's id is below the request's, then asserts 170, `REJ`, `REPLACE_REJ`. Before the fix it failed: the client order had taken 171 | PASS |
| AC-2 | Confirmation on another instance: new price | `ClientReplaceTwoInstanceIntegrationTest#confirmationOnTheOtherInstanceAppliesClientPrice`: same id condition, asserts 171, no cancel state, `REPLACE` | PASS |
| AC-3 | Refusal, then a confirmation: price kept | `ClientReplaceIntegrationTest#refusalBeforeTheLastConfirmationKeepsClientPrice` | PASS |
| AC-4 | Refusing market order filled meanwhile: new price | `ClientReplaceIntegrationTest#refusalOfAnOrderFilledMeanwhileDoesNotDecide` | PASS |
| AC-5 | An earlier refusal does not count | `ClientReplaceIntegrationTest#earlierRefusalDoesNotCountForALaterReplace` | PASS |
| AC-6 | The build fails on queries that compare or order by event id | `EventOrderArchitectureTest`: `productionClassesComply`, one `reports…` test for each of 4 fixtures, `findsEventIdUsedAsOrder` (13 queries), `allowsOtherUses` and `allowsVersionsSelectedIdsAndOrderIds`. While the unused query still existed, `productionClassesComply` failed and named only that query | PASS |

## Goal Assessment

The goal is met. The fault was reproduced with two instances before the fix, and the same test passes with it. The
decision uses the client order's own `CHILD_REPLACE_REJ` events by version, as the goal asks, and the unused query is
gone.

The goal says "a static check forbids comparing OrderEvent.id". The approved AC-6 narrows this to repository queries.
Not checked: Java code that compares `OrderEvent.getId()`, SQL outside repositories, a sort passed at run time, and a
selected id sorted by its column alias. The rule's Javadoc and design decision D5 state this. The only known use outside
repositories is the checksum in `ReplicaVerifier`, which does not depend on commit order.

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract involved |
| P-02 | Specification before code, generated models only | N/A | No API or message change |
| P-03 | Never edit generated code | PASS |  |
| P-04 | Contracts evolve compatibly | N/A | No contract change |
| P-05 | Every state change is recorded in the event log | PASS | Appending is unchanged; the decision reads the log by version |
| P-06 | Kafka only through the transactional outbox | PASS |  |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change |
| P-08 | Concurrency and idempotency are explicit | PASS | Versions of one order are compared under the root lock; `EventOrderArchitectureTest` keeps event ids out of repository queries |
| P-09 | Commands and queries stay separate | PASS |  |
| P-10 | State transitions go through the state machine and task pipeline | PASS | The transition is still checked by `PendingRequestResolver`, the listed exception |
| P-11 | Layering and conventions | PASS |  |
| P-12 | Jackson 3 only | N/A | No JSON handling |
| P-13 | Errors and validation follow the framework specs | N/A | No new error or validation |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | AC-1 and AC-6 failed before the change; AC-2 to AC-5 guard behaviour that must stay |
| P-15 | Observability | PASS | No new flow; the debug line of the resolver stays |
| P-16 | Security | N/A | No input, secret or access rule involved |
| P-17 | Simplicity and dependencies | PASS | One query changed, one removed, no dependency added |
| P-18 | Modules build standalone | PASS | oms-core passes `./gradlew check` on its own |
| P-19 | Documentation follows behaviour | PASS | order-tree, NFR-011 and testing pages updated |

## Reviews

| Review | Ran | Findings |
|---|---|---|
| code-review | yes | 0 |
| security-review | n/a: no security-relevant path is changed | 0 |
| acceptance-review | yes | 7 |

The code review ran before the build check was rewritten for F-1 and F-5. Those changes are in test code and were covered
by the second round of the acceptance review and by tests. The fix of F-5 is a few lines and was not reviewed again.

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | acceptance-review | The build check missed common forms, such as a bare `id` next to an alias, row values and `id(e)` | fixed | An event id is allowed only in a select list (design D5); the forms are test cases that failed first |
| F-2 | acceptance-review | `delivery/testing.md` did not list the new rule | fixed | Row for P-08 added |
| F-3 | acceptance-review | The proposal links to the architecture review, which was not committed | fixed | The review is committed with this ticket |
| F-4 | acceptance-review | Index `idx_order_events_root_order_id` seems to have no reader left | rejected | Out of scope, needs a migration; see Follow-ups |
| F-5 | acceptance-review | Second round: comparisons and sorts inside a select list were no longer reported | fixed | Checked on the whole query; three test cases that failed first |
| F-6 | acceptance-review | Second round: a select list with `extract(… from …)` before the id is reported although it is allowed | rejected | No query does this and it fails loudly; the Javadoc says how to write it |
| F-7 | acceptance-review | Second round: the design's AC-6 row did not name the two query-text tests | fixed | Added to the row |

## Automated Evidence

`spec verify` finished on 2026-12-30 at 13:35 UTC with result `pass`; the policy check had no error and no warning.

| Module | Command | Exit code |
|---|---|---|
| oms-core | `./gradlew check` (31 min) | 0 |
| oms-knowledge-base | okf-check, its tests, check-kb-refs, docs-check, its tests | 0 |

oms-core ran 1,515 unit tests and 726 integration tests, with no failure. Five were skipped: the load, profile and
throughput runners `LoadBaselineSummaryRunnerTest`, `LoadSuiteRunnerTest`, `CreatePathComparisonRunnerTest`,
`CreatePathProfileRunnerTest` and `OutboxRelayThroughputRunnerTest`.

## Follow-ups

- Drop the index `idx_order_events_root_order_id` on `(root_order_id, id)` if no reader is left, and correct
  `oms-knowledge-base/framework/event-log.md`, which describes it as the history of an order tree. It could go into
  SPEC-0190. No ticket yet.

## Verdict

Verdict: GOAL MET
