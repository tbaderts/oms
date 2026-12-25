# Verification — SPEC-0147: Check event log completeness for every changed order

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

All ran and passed in the latest `spec verify`.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | 200 consistent orders: gauges 0, counter +200 | `EventLogCoverageIntegrationTest#consistentOrdersAreCoveredAndCounted` | PASS |
| AC-2 | `tx_nr` ahead of the events is reported and logged | `EventLogCoverageIntegrationTest#aTxNrAheadOfTheEventsIsInconsistent` | PASS |
| AC-3 | A missing version is a gap | `EventLogCoverageIntegrationTest#aMissingVersionIsAGap` | PASS |
| AC-4 | An order not changed since the last run is not read | `EventLogCoverageIntegrationTest#anOrderNotChangedSinceTheLastRunIsNotRead`. An order changed within the 2-minute overlap is read and counted twice, as the design states | PASS |
| AC-5 | A command committing during the check is not reported | `EventLogCoverageIntegrationTest#aCommandCommittingDuringTheCheckIsNotReported`: 60 orders by real commands on a second thread | PASS |
| AC-6 | Found after a restart | `EventLogCoverageIntegrationTest#theFirstRunLooksBack` | PASS |
| AC-7 | Without leadership: no query, no finding | `EventLogReconcilerTest#withoutLeadershipItRunsNothingAndReportsZero` | PASS |
| AC-8 | Archived orders are not reported | `EventLogCoverageIntegrationTest#archivedOrdersAreNotReported`: the retention job's deletes, not the job itself | PASS |
| AC-9 | 20,000 orders within 5 s, one query, no `order_events` | `EventLogCoverageIntegrationTest#twentyThousandOrdersInOneStatement`, `#aLongLookBackRunsInSlices` | PASS |
| AC-10 | The alert fires, stays quiet, resolves | `AlertRuleEvaluationTest` with four new cases | PASS |
| AC-11 | The rule loads, has its annotations and runbook | `AlertRulesProvisioningTest`, `AlertingProvisioningContainerTest` | PASS |

## Goal Assessment

The goal is met: every order that got an event is checked, not a sample of 60, and any finding raises an alert.

Limits, all stated in the knowledge base:
- An `orders` row changed without an event, and an order whose only recent event was deleted, have no new key.
  Only the sample can find them.
- An order changed while nothing ran the check for longer than the look-back (1 h) is not checked until its next event.
- A finding is reported by one or two runs, so the alert resolves although nothing was repaired. The log keeps the order.
- A run that fails is logged, but no alert covers a check that fails every time.

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract involved |
| P-02 | Specification before code, generated models only | N/A | No API or model change |
| P-03 | Never edit generated code | N/A | No generated file touched |
| P-04 | Contracts evolve compatibly | N/A | No contract change |
| P-05 | Every state change is recorded in the event log | PASS | This checks the policy at runtime; nothing is repaired or written |
| P-06 | Kafka only through the transactional outbox | N/A | Nothing is published |
| P-07 | Schema changes through new Liquibase changesets | PASS | New changelog 033 with tag and rollbacks; the default is set on the primary only |
| P-08 | Concurrency and idempotency are explicit | PASS | One statement per slice sees one snapshot; the overlap covers late commits; leader only |
| P-09 | Commands and queries stay separate | N/A | No API |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No transition |
| P-11 | Layering and conventions | PASS | A component in `service/reconciliation`; ArchUnit rules pass |
| P-12 | Jackson 3 only | PASS | `tools.jackson` only |
| P-13 | Errors and validation follow the framework specs | N/A | No request path; a failed run is logged by the existing handler |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Every AC has a test. The planned tests were seen failing first; those added for the review findings and the double row were written with their fixes |
| P-15 | Observability | PASS | Counter, gauges, WARN lines, dashboard series and a critical alert with a runbook |
| P-16 | Security | PASS | Bound parameters; only order ids and versions are logged |
| P-17 | Simplicity and dependencies | PASS | One class, no dependency. The gate's warning is about `docker-compose.yml`, which this ticket does not change |
| P-18 | Modules build standalone | PASS | oms-core only |
| P-19 | Documentation follows behaviour | PASS | Knowledge base and CLAUDE.md updated; the point-in-time review page is not rewritten, `log.md` closes R-10 |

## Independent Review

The `spec-reviewer` agent read the code and tests (it ran nothing): goal met on condition that `spec verify`
passes, no blocking finding. The fixes were made after the review and were not reviewed again.

1. The `now()` default on the replica could give a key another time than the primary's and keep its order from being
   archived: **fixed**, own changeset with `context: primary`, tested. Derived from how replication fills missing
   columns, not reproduced.
2. A slice that keeps failing hid what the good ones had found, and the sample: **fixed**, tested.
3. No results on disk for four test classes: **resolved**, all four ran in `spec verify`.
4. The covered series flattened the findings on panel 13: **fixed**, right-hand axis.
5. Pages that still said "sampling": **fixed** in ADR-008 and the target architecture.
6. An order whose only recent event was deleted: **documented**.

## Automated Evidence

`evidence/last-run.json`, PASS on 2026-12-25; every command exited 0.

| Module | Tests |
|---|---|
| oms-core | 1,376 unit (4 skipped), 629 integration (1 skipped) |
| oms-knowledge-base | its five checks |

## Follow-ups

- An alert for a reconciliation that keeps failing; today only the ERROR line shows it.

## Verdict

Verdict: GOAL MET
