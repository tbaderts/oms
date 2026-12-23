# Proposal — SPEC-0147: Check event log completeness for every changed order

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The check that the event log is complete looks at about one order in a thousand. This is finding
R-10 of the
[architecture review](../../../oms-knowledge-base/architecture/assessments/architecture-review-2026-12-16.md).

- `EventLogReconciler` runs every five minutes on the instance that holds the scheduler
  leadership. It compares 50 recent and 10 random orders with their latest event and reports
  through the gauges `oms.event_log.inconsistent` and `oms.event_log.gaps`.
- At 200 orders per second, 60 orders every five minutes is about one in a thousand.
- No alert rule reads the two gauges. A finding is a log line and a number on a dashboard.
- The event log is complete by discipline, not by construction
  ([ADR-008](../../../oms-knowledge-base/architecture/decisions/ADR-008-no-event-sourcing-framework.md)).
  This check is what stands behind that discipline.

If nothing is done, an order whose state and event log have drifted apart is found by chance.

## What Changes

- **A set-based check covers every order changed since the last run.** For each such order it
  verifies that `orders.tx_nr` equals the highest version in `order_event_keys` and equals the
  number of keys. It is one query and reads no snapshot.
- **It reports through the existing gauges.** An order whose `tx_nr` differs from its highest
  version counts in `oms.event_log.inconsistent`. An order whose versions are not 1 to n without a
  gap counts in `oms.event_log.gaps`. The gauges hold the result of the latest run.
- **Each finding is logged** with the order id, `tx_nr`, the highest version and the number of
  keys. At most 20 findings are logged per run, with the total.
- **A new counter reports how many orders the set-based check covered.**
- **The sampled snapshot comparison stays** as it is.
- **A new alert rule `oms-event-log-inconsistent`** fires when either gauge is above 0. It has a
  runbook section and rule tests.
- The check runs on one instance, the scheduler leader, as today.

## Scope

### In scope

- The set-based check, its schedule and its metrics in oms-core.
- The alert rule, its rule tests and its runbook section.
- The knowledge-base pages on the event log and observability.

### Out of scope

- **Repairing an inconsistent order.** The runbook says how to look at it; a repair tool is its own
  ticket.
- **Comparing snapshots for every changed order.** That stays sampled, because it reads the
  snapshots.
- **Checking the outbox or the executions against the event log.**
- **Running the check on the replica.**
- **The alerts of SPEC-0140.** This ticket adds only the rule for its own gauges.

## Acceptance Criteria

- **AC-1** — Given 200 orders changed since the last run, all consistent, when the check runs,
  then both gauges are 0 and the covered-orders counter rises by 200.
- **AC-2** — Given one of those orders whose `tx_nr` is one higher than its highest event version,
  when the check runs, then `oms_event_log_inconsistent` is 1, and a log line names the order with
  its `tx_nr`, highest version and number of keys.
- **AC-3** — Given an order whose keys have versions 1, 2 and 4, when the check runs, then
  `oms_event_log_gaps` is 1 and the order is named in the log.
- **AC-4** — Given an order that was not changed since the last run, when the check runs, then it
  is not read: the covered-orders counter does not count it.
- **AC-5** — Given a command that commits while the check runs, when the check completes, then
  that order is not reported, and it is covered by this run or the next one.
- **AC-6** — Given an inconsistency that arose while no instance ran the check, for a restart of
  10 minutes, when the check next runs, then the order is found.
- **AC-7** — Given an instance that does not hold the scheduler leadership, when the schedule
  fires, then it runs no query and reports no finding.
- **AC-8** — Given orders that the retention job has archived, when the check runs, then none of
  them is reported.
- **AC-9** — Given 20,000 orders changed since the last run, when the check runs against
  PostgreSQL in the integration test, then it completes within 5 seconds with one query on the
  keys, and reads no row of `order_events`.
- **AC-10** — Given either gauge above 0 at an evaluation, when the rules are evaluated, then
  `oms-event-log-inconsistent` fires as critical. With both at 0 it stays quiet, and it resolves
  when a later run finds nothing.
- **AC-11** — Given the provisioned rule, when the provisioning tests run, then it loads, carries
  `summary`, `description` and `runbook_url`, and the runbook heading exists in observability.md.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-core, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | None |
| Data (tables, migrations) | None expected. If the query needs an index on the orders' change time, one new Liquibase changelog adds it (design) |
| Events / Kafka topics | None |
| Consumers (oms-ui, downstream) | The `alert-sink` receives one more kind of notification |
| Knowledge base | The event-log page under `domain/model/` (reconciliation), `infrastructure/observability.md` (metrics, alert table, runbook), CLAUDE.md (alert list), `log.md` (R-10 closed) |

## Open Questions

- [resolved] How does the check know which orders changed? → assumption: by the order's last
  change time against the start of the previous run, with an overlap, so that no order falls
  between two runs. The design fixes the column and the overlap.
- [resolved] What happens on the first run after a start? → assumption: it looks back over a
  configured window (default one hour), which AC-6 covers.
- [resolved] One alert rule or two? → one, on both gauges. The operator's first step is the same.
- [resolved] Does a finding stay visible until it is repaired? → assumption: no. The gauges hold
  the latest run, so an order that is not changed again drops out of the next set-based run. The
  alert has fired by then, and the log line names the order. The runbook says so.
- [deferred] A run that exceeds the statement timeout (SPEC-0136) on a very large backlog. → The
  window bounds the set. The design states the expected size at the target load.
