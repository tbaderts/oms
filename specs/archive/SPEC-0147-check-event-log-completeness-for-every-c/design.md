# Design — SPEC-0147: Check event log completeness for every changed order

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- **`EventLogReconciler`** (`oms-core/src/main/java/org/example/oms/service/reconciliation/`)
  runs every five minutes on the scheduler leader (`leadership.holds(Role.SCHEDULER)`).
  - It samples 50 recent and 10 random orders. For each it compares the `orders` row with the
    latest snapshot and checks that the versions have no gap.
  - It sets the gauges `oms.event_log.inconsistent` and `oms.event_log.gaps` to the counts of the
    latest run, and counts the orders in `oms.event_log.sampled`.
  - An instance that loses the leadership keeps its last gauge values until it restarts.
- **`order_event_keys`** (changelog 017) holds one row `(order_id, version, command_id)` per
  event, written by the trigger `order_events_record_key` in the statement that inserts the
  event. Its primary key is `(order_id, version)`. The trigger's insert names its three columns.
- **`orders.tx_nr`** is the version of the order's latest event. `orders` has no column that says
  when a row last changed, and no index that could find recently changed rows.
- **Retention** (`RetentionJob`) deletes an archived order's rows from every history table,
  `order_event_keys` and `orders` included, in one transaction.
- **The replica** is migrated by oms-core with the same changelog (`ReplicaSchema`), and
  `order_event_keys` is in the publication `oms_history`. Changelog 026 added a column to a
  published table the same way this design does.
- **Database limits** (SPEC-0136): a statement may run 30 seconds; a transaction that sends
  nothing is ended after 60 seconds.
- **Alerting**: rules are in `oms-core/grafana/provisioning/alerting/oms-rules.yml`, their
  promtool cases in `rule-tests.yml`, and `AlertRulesProvisioningTest` lists the rule ids in
  `RULE_UIDS`. Gauges arrive in Mimir as `oms_event_log_inconsistent` and `oms_event_log_gaps`
  with `service_name="oms-core"`. Panel 13 of the `oms-overview` dashboard shows them.
- The existing test is `EventLogReconcilerIntegrationTest`.

Closest example: the sampled check itself, and SPEC-0100's alert rules.

## Approach

### 1. Knowing which orders changed

`order_event_keys` gets the column `recorded_at`, filled by the database when the key is written,
and an index on it. An order has changed since a point in time when it has a key recorded since
then.

- The trigger is not changed: its insert names three columns, so the new one takes its default
  `now()`, the start time of the command's transaction.
- Nothing is added to the `orders` row. An indexed change time there would be written on every
  command and would end the in-place updates that fills on a partially filled order get today.
- **What this does not see:** a change to an `orders` row that wrote no event. That order is not
  in the set. The sampled snapshot comparison stays for that case, as the proposal says, and the
  knowledge base states the limit.

### 2. The set-based check

New class `org.example.oms.service.reconciliation.EventLogCoverageCheck`, with one statement per
time slice (`JdbcTemplate`, the pooled connection, so the limits of SPEC-0136 apply):

```sql
WITH changed AS (
  SELECT DISTINCT order_id FROM order_event_keys
  WHERE recorded_at >= ? AND recorded_at < ?
), checked AS (
  SELECT c.order_id, o.tx_nr, k.max_version, k.min_version, k.n
  FROM changed c
  LEFT JOIN orders o ON o.order_id = c.order_id
  CROSS JOIN LATERAL (
    SELECT max(version) AS max_version, min(version) AS min_version, count(*) AS n
    FROM order_event_keys WHERE order_id = c.order_id) k
)
SELECT count(*) AS covered,
       coalesce(jsonb_agg(jsonb_build_object(
           'orderId', order_id, 'txNr', tx_nr, 'highestVersion', max_version,
           'lowestVersion', min_version, 'keys', n))
         FILTER (WHERE tx_nr IS DISTINCT FROM max_version OR n <> max_version OR min_version <> 1),
         '[]'::jsonb) AS findings
FROM checked
```

- One statement sees one snapshot of the database. A command that commits while it runs is
  either wholly in it or wholly absent, key and `tx_nr` together (AC-5). An order archived while
  it runs is likewise wholly there or wholly gone (AC-8).
- A finding is **inconsistent** when `tx_nr` differs from the highest version, or the order has
  keys and no `orders` row. It is a **gap** when the number of keys differs from the highest
  version or the lowest version is not 1; with the primary key that is the same as "not 1 to n".
  An order can be both.
- The statement reads `order_event_keys` and `orders` only: no row of `order_events`, no snapshot.

### 3. Slices and the watermark

`EventLogCoverageCheck` keeps `checkedUntil`, the time up to which every key has been covered, in
memory.

```
now  = select now()                         -- the database's clock, the one recorded_at uses
from = checkedUntil is unknown ? now − lookback : checkedUntil − overlap
for each slice [a, b) of at most `window` from `from` to `now`:
    run the statement for [a, b)
    checkedUntil = b
```

| Setting | Default | Why |
|---|---|---|
| `oms.reconciliation.coverage.lookback` | `1h` | The first run after a start or a change of leader has no watermark. An inconsistency that arose while no instance checked is found if the gap was shorter (AC-6) |
| `oms.reconciliation.coverage.overlap` | `2m` | `recorded_at` is the start of the transaction; a transaction that began before the previous run and committed after it would otherwise fall between two runs. Two minutes is above the 60-second limit on an open transaction |
| `oms.reconciliation.coverage.window` | `10m` | Bounds one statement. A normal run is one slice |
| `oms.reconciliation.coverage.max-logged` | `20` | Findings logged per run |

- **Expected size at the target load** (200 orders a second, about four events an order): a
  normal run covers 7 minutes, about 84,000 orders and 340,000 keys, read from two indexes. The
  first run after a start covers an hour in six slices of about 120,000 orders each.
- A slice that fails (a statement timeout, a lost connection) ends the run with the existing
  error log line. The watermark stays where the last good slice ended, so the next run resumes
  there and does not repeat the whole look-back.
- An order with keys in the overlap or in two slices is checked twice. The gauges count distinct
  orders; the covered counter counts checks.
- When the instance does not hold the leadership, the watermark is forgotten, so the look-back
  applies when it leads again.

### 4. One run, one result

`EventLogReconciler.reconcile()` calls the coverage check first, then the sample as today.

- The gauges are set once per run to the number of distinct orders found by either check.
- `Result` gains `covered`. New counter **`oms.event_log.covered`**: orders checked by the
  set-based check on this instance.
- Log lines, at WARN, one per finding, at most `max-logged` per run:
  - `Event log inconsistent for order {}: txNr={} highestVersion={} keys={}`
  - `Event log gap for order {}: txNr={} highestVersion={} keys={}`
  - when more were found: `Event-log reconciliation: {} more findings not logged ({} in total)`.
- The run's INFO line becomes
  `Event-log reconciliation: {} orders covered, {} sampled, {} inconsistent, {} with gaps`.
- **An instance without the leadership** runs no query (as today) and now sets both gauges to 0.
  Otherwise an instance that found something and then lost the leadership would report it until
  it restarts, and the new alert would never resolve.

### 5. The alert rule

`oms-event-log-inconsistent` in `oms-rules.yml`, in the form of the existing rules (query A,
threshold C):

| Field | Value |
|---|---|
| Expression A | `max(oms_event_log_inconsistent{service_name="oms-core"}) + max(oms_event_log_gaps{service_name="oms-core"})` |
| Condition C | A above 0 |
| `for` | `0s`: a finding is in the gauges for one run only, so the rule fires at the first evaluation that sees it |
| Severity | `critical` |
| `noDataState` / `execErrState` | `OK` / `Error`, as `oms-dead-letters` |
| Annotations | `summary`, `description` (says the order ids are in the oms-core log), `runbook_url` ending `#oms-event-log-inconsistent`, `__dashboardUid__: oms-overview`, `__panelId__: "13"` |

It resolves when a later run finds nothing. The runbook section says that a finding is reported
by one run, where to find the order ids (Loki, `Event log inconsistent` / `Event log gap`), how to
compare the order with its events (`/api/query` history, `order_event_keys`), and that repair is
manual.

Mapping of the proposal's What Changes: set-based check → parts 1 to 3; existing gauges, logged
findings and the counter → part 4; the sample stays → part 4; the alert rule → part 5; leader only
→ part 4.

## Contract Changes

None — no OpenAPI or Avro change. New metric `oms.event_log.covered` (counter); the two gauges
keep their names and meaning.

## Data & Persistence

One new changelog, `0NN-order-event-keys-recorded-at.yaml`, with the next free number when the
ticket is implemented (030 is taken by SPEC-0142), included in `db.changelog-master.yaml`. It has
no context, so the replica gets it too, as with changelog 026.

```yaml
- changeSet:
    id: 0NN-tag-before-order-event-keys-recorded-at
    changes:
      - tagDatabase: { tag: before-0NN-order-event-keys-recorded-at }
- changeSet:
    id: 0NN-order-event-keys-recorded-at
    changes:
      - sql: ALTER TABLE order_event_keys ADD COLUMN recorded_at TIMESTAMPTZ
      - sql: ALTER TABLE order_event_keys ALTER COLUMN recorded_at SET DEFAULT now()
      - sql: CREATE INDEX idx_order_event_keys_recorded_at ON order_event_keys (recorded_at)
    rollback:
      - sql: DROP INDEX idx_order_event_keys_recorded_at
      - sql: ALTER TABLE order_event_keys DROP COLUMN recorded_at
```

- The column is added without a default and the default is set afterwards, so existing keys keep
  `NULL`: they count as "not changed since any time" and the first run does not read the whole
  history. Nothing is backfilled.
- A plain `CREATE INDEX`, as in SPEC-0142: the table is small in every environment that exists.
- No entity maps `order_event_keys`, so `ddl-auto: validate` is not affected.
- On the replica the column arrives with the replicated rows. Between the primary's and the
  replica's migration at start-up, replication of this table waits and then catches up, as for
  every column added to a published table.

## Events & Messaging

None — no topic, schema or consumer changes. The alert reaches the `alert-sink` through the
existing contact point.

## Domain, State & Orchestration

No order state or transition changes. The check reads and reports; it never repairs.

- Scheduling is unchanged: the existing `@Scheduled` method, its interval and its leadership
  guard.
- Failure: an exception in the coverage check is caught by the existing handler in `scheduled()`;
  the sample does not run in that run, and the gauges keep their values.

## Alternatives & Decisions

- **D1 — The change time is on the key row, not on the order row.** Alternative: a change time on
  `orders` with an index. Rejected: an index entry written on every command, and fills on a
  partially filled order stop being in-place updates. The key row is written once and never
  updated, and its index only grows at one end. Cost: the set is "orders that got an event", so a
  row changed without an event is left to the sample (part 1).
- **D2 — Not `order_events.time_stamp`.** It would need no schema change, but it reads event rows,
  which AC-9 excludes, and those rows are the wide ones.
- **D3 — A B-tree index, not BRIN.** Retention deletes old keys and new ones reuse their pages,
  so the physical order of the table stops following time, which BRIN depends on.
- **D4 — Counting in SQL, findings as one JSON value.** Alternative: return one row per covered
  order. Rejected: about 84,000 rows every five minutes to count them in Java.
- **D5 — Slices and a watermark** answer the proposal's deferred question on the statement
  timeout: without them a first run that times out would time out again every five minutes.
- **D6 — Keys without an `orders` row are reported as inconsistent.** Retention removes both in
  one transaction, so on the primary this can only be a fault.
- **D7 — Gauges go to 0 on an instance that does not lead.** Needed for the alert to resolve
  after a change of leader.
- **D8 — The watermark is in memory.** Alternative: a table. Rejected: the look-back covers a
  restart, and a longer outage is covered by raising one setting.
- No new dependency and no build change.

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| One more index entry per event on the command path | The index grows at its right edge only; the load test of SPEC-0144 measures the path. The cost is stated in the knowledge base |
| The first run after a long outage misses older changes | `lookback` is a setting; the runbook names it. The sample still runs |
| A transaction open longer than the overlap | The database ends idle transactions after 60 seconds; the overlap is 2 minutes and a setting |
| A finding disappears from the gauges after one run | The alert fires with `for: 0s` and the log names the order; the runbook says so |
| SPEC-0143 changes `EventLogReconciler` too (a third sampled check) | This ticket adds a class and a call; the two are implemented one after the other in oms-core |
| The changelog number collides with another open ticket | The number is taken when the ticket is implemented |
| Clock difference between instances | Only the database's clock is used, for `recorded_at` and for the slices |

## Test Strategy

`EventLogCoverageIntegrationTest` is a new class in `org.example.oms.integration` (PostgreSQL by
Testcontainers, tagged `integration`), with the scheduler off as in
`EventLogReconcilerIntegrationTest`. Orders and keys for the volume tests are written by SQL with
`generate_series`.

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration | `EventLogCoverageIntegrationTest#consistentOrdersAreCoveredAndCounted` | 200 orders with events: both gauges 0, `oms.event_log.covered` rises by 200 |
| AC-2 | integration | `EventLogCoverageIntegrationTest#aTxNrAheadOfTheEventsIsInconsistent` | After `UPDATE orders SET tx_nr = tx_nr + 1` on one of them: `oms.event_log.inconsistent` is 1, and a WARN line has the order id, `txNr`, `highestVersion` and `keys` |
| AC-3 | integration | `EventLogCoverageIntegrationTest#aMissingVersionIsAGap` | Keys 1, 2 and 4: `oms.event_log.gaps` is 1 and the order is named in the log |
| AC-4 | integration | `EventLogCoverageIntegrationTest#anOrderNotChangedSinceTheLastRunIsNotRead` | After a run, a second run with no new events adds only the overlap's orders; with `recorded_at` moved back beyond the overlap it adds 0 |
| AC-5 | integration | `EventLogCoverageIntegrationTest#aCommandCommittingDuringTheCheckIsNotReported` | Commands are applied on a second thread while `reconcile()` runs in a loop: no finding in any run, and every order is counted as covered by the end |
| AC-6 | integration | `EventLogCoverageIntegrationTest#theFirstRunLooksBack` | An inconsistency with `recorded_at` 10 minutes ago and a fresh check instance (no watermark): found |
| AC-7 | unit | `EventLogReconcilerTest#withoutLeadershipItRunsNothingAndReportsZero` (new class) | With `Leadership` refusing: no interaction with `JdbcTemplate` and the repositories, both gauges 0 |
| AC-8 | integration | `EventLogCoverageIntegrationTest#archivedOrdersAreNotReported` | Orders whose rows are deleted from every history table as `RetentionJob` does: not covered, not reported |
| AC-8 | integration | `EventLogCoverageIntegrationTest#keysWithoutAnOrderRowAreInconsistent` | Keys left without their `orders` row are reported (D6) |
| AC-9 | integration | `EventLogCoverageIntegrationTest#twentyThousandOrdersInOneStatement` | 20,000 orders with four keys each: the check returns within 5 seconds; `SqlCounter`-style inspection of the statements shows one that names `order_event_keys` and none that names `order_events` |
| AC-9 | integration | `EventLogCoverageIntegrationTest#aLongLookBackRunsInSlices` | With `window` 10 minutes and keys spread over 35 minutes: four statements, and a failure injected in the third leaves the watermark at the end of the second |
| AC-10 | rule test | `AlertRuleEvaluationTest` with the cases `event log inconsistent fires`, `event log gap fires`, `event log clean stays quiet`, `event log finding resolves` in `rule-tests.yml` | Fires as critical with either gauge above 0, stays quiet with both 0, and is no longer firing after the gauges return to 0 |
| AC-11 | unit | `AlertRulesProvisioningTest#everyRuleUsesMimirAndIsRoutedToTheContactPoint` (`RULE_UIDS` extended), `#everyRuleCarriesItsAnnotationsAndLinksAnExistingPanel` and the new `#eventLogRuleHasItsRunbookHeading` | The rule loads with `summary`, `description` and `runbook_url`; `observability.md` has the heading `oms-event-log-inconsistent` |
| AC-11 | integration | `AlertingProvisioningContainerTest` (existing) | Grafana provisions the file with the new rule |
| (migration) | integration | `EventLogCoverageIntegrationTest#existingKeysHaveNoRecordedAtAndNewOnesDo` | After the migration a key inserted by the trigger has `recorded_at`; a key written before has `NULL` and is not in the set |

The existing `EventLogReconcilerIntegrationTest` stays green: the sample is unchanged, and its
assertions on the gauges hold because the coverage check finds the same orders.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract involved |
| P-02 | Specification before code, generated models only | n/a | No API or model changes |
| P-03 | Never edit generated code | n/a | No generated code touched |
| P-04 | Contracts evolve compatibly | n/a | No contract; the metric names are additive |
| P-05 | Every state change is recorded in the event log | comply | This is the check behind the policy; it writes no state |
| P-06 | Kafka only through the transactional outbox | n/a | No messaging |
| P-07 | Schema changes through new Liquibase changesets | comply | A new changelog with a tag and a rollback; 001–029 untouched |
| P-08 | Concurrency and idempotency are explicit | comply | One statement per slice sees one snapshot; the overlap covers late commits; leader only |
| P-09 | Commands and queries stay separate | n/a | No API |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No transition |
| P-11 | Layering and conventions | comply | A component in `service/reconciliation` next to the reconciler, `JdbcTemplate` as the reconciler uses it |
| P-12 | Jackson 3 only | comply | The findings are parsed with `tools.jackson` |
| P-13 | Errors and validation follow the framework specs | n/a | No request path; a failed run is logged by the existing handler |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC has a test above |
| P-15 | Observability | comply | A counter, the two gauges, WARN lines with the order id, an alert with a runbook, a dashboard series |
| P-16 | Security | n/a | No endpoint, no secret; log lines carry order ids and versions only |
| P-17 | Simplicity and dependencies | comply | One class, one statement, one column; no dependency |
| P-18 | Modules build standalone | comply | oms-core only |
| P-19 | Documentation follows behaviour | comply | The pages below are updated |

## Knowledge Base Updates

- `oms-knowledge-base/domain/model/order-event.md` — the `recorded_at` column of the keys, the
  set-based check, what it covers and what it leaves to the sample.
- `oms-knowledge-base/capabilities/functional-requirements/FR-052-reconcile-event-log.md` and
  `capabilities/event-sourcing-and-replay.md` — coverage of every order that got an event.
- `oms-knowledge-base/infrastructure/observability.md` — `oms.event_log.covered`, the alert in
  the alert table, the runbook section `oms-event-log-inconsistent`, the settings.
- `oms-knowledge-base/architecture/assessments/architecture-review-2026-12-16.md` and `log.md` —
  R-10 closed.
- `CLAUDE.md` — the alert list in Monitoring.
- `oms-core/grafana/dashboards/oms-overview.json` — panel 13 gets the covered series.
- `oms-core/src/main/resources/application.yml` — the four settings with their comments.
