# Verification — SPEC-0133: Cockpit dashboards with Kafka and Postgres coverage

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Live checks ran on the compose stack on 2026-12-16 on the final code (the scripts read the panel
queries from the dashboard JSON). Their transcripts are kept with the ticket (review finding 4):
- `live-checks/infrastructure-monitoring-check.log`: exit 0, `checks=22 failed=0`;
- `live-checks/lgtm-smoke-test.log`: exit 0, with `dashboard-panel-check.ps1`
  `panels=95 failed=0 unexpected-empty=0`.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | First row of OMS Overview: one health tile per component, each 1 | `GrafanaDashboardsTest#cockpitRowHasOneHealthTilePerComponent` (row "Cockpit" first, exactly the 8 tiles, each reads its `service_name`, `last_over_time(…[1m])`, ends `or on() vector(0)`, UP/DOWN mappings); live `S133-AC-1` all eight tiles read 1 | PASS |
| AC-2 | Stopped service / database reads 0 (not empty) within 2 min, others 1; back to 1 after start | live `S133-AC-2`: exchange-simulator stopped → its tile 0, others 1, within 120 s; started → 1 within 120 s; same for postgres-replica. `Test-Tiles` fails on an empty result (`$null`) | PASS |
| AC-3 | Broker-side consumer-group lag > 0 for a stopped consumer, shown on the lag panel | live `S133-AC-3`: simulator stopped, 20 orders sent, `kafka_consumergroup_lag{consumergroup="exchange-simulator"}` = 20 and the panel "Consumer-group lag by group and topic" returns the series with value > 0 | PASS |
| AC-4 | Connections, tx/s, deadlocks, size, cache hit ratio for primary and replica, told apart by a label | live `S133-AC-4`: each of the five panel queries returns `service_name` postgres and postgres-replica; `dashboard-panel-check.ps1` PASS on all Postgres panels | PASS |
| AC-5 | Slot lag and heartbeat lag return data; slot lag grows while the replica is stopped | live `S133-AC-5`: both return data; replica stopped + 20 orders → slot lag 0 → 191000 bytes | PASS |
| AC-6 | Coverage check exits 0 only when every registered metric is on a dashboard or excluded with a reason, names the metric otherwise | `DashboardMetricCoverageTest#everyRegisteredMetricIsOnADashboard`, `#anUncoveredMetricIsNamed` (fixture → names `oms_fixture_missing`), `#excludedMetricsAreStillRegistered`; `SourceMetersTest#parsesRegistrationForms`, `#readsTheRealModules`. Red on 2026-12-16 with exactly the 23 uncovered metrics before T-5..T-7 | PASS |
| AC-7 | Panel check: no FAIL, no unexpected EMPTY, new panels included, exit 0 | `lgtm-smoke-test.ps1` `S82-AC-7`: `dashboard-panel-check.ps1 exits 0 … panels=95 failed=0 unexpected-empty=0`, oms-infrastructure listed | PASS |
| AC-8 | Lag and database rules load in folder OMS; stopping the replica fires the database rule and alert-sink receives it | `AlertRulesProvisioningTest` (uids, Mimir, routing, annotations, panel links), `AlertRuleEvaluationTest#rulesFireOnlyWhenTheirThresholdIsCrossed` (promtool: quiet/pending/firing for both rules, Control Center groups never fire, replica-only firing), `AlertingProvisioningContainerTest#rulesAreProvisionedReadOnlyInFolderOms`; live `S133-AC-8`: `OMS database unreachable` Firing for postgres-replica/critical, alert-sink logged the FIRING POST | PASS |
| AC-9 | KB checks pass; observability.md covers cockpit, Kafka/Postgres metrics and panels, runbooks | okf-check 0 errors (no warning on the changed pages), check-kb-refs 0 findings, docs-check 0 errors, both tool test suites pass; observability.md sections "Kafka and Postgres metrics", Dashboards (Cockpit, Services row, OMS Infrastructure), Alerts table rows and runbooks `oms-kafka-consumer-lag`, `oms-database-down`, "Checking it" | PASS |

## Goal Assessment

The goal had four parts:
- **Cockpit view of services and service health in the overview dashboard**: the Cockpit row is
  the first thing on OMS Overview, one UP/DOWN tile for each OMS service instance and for Kafka and
  both databases, plus six headline tiles linking to the detail dashboards. Proven to turn DOWN on
  a real outage (AC-2).
- **Cover all features and metrics of OMS**: every meter the five OMS modules register in code is
  queried by a dashboard, enforced by a test that fails on any new uncovered meter (AC-6). The
  scan found four meters more than the proposal listed; they are covered too.
- **Kafka metrics, in particular consumer lag**: broker-side lag per group, topic and partition,
  group members, topic throughput and partitions, plus a lag alert (AC-3, AC-8). The client-side
  Kafka metrics already on OMS Services stay.
- **Postgres coverage, replica, replication lag**: up, connections, transactions, deadlocks, size,
  cache hit ratio for both servers, slot lag and slot state on the primary next to the heartbeat
  lag, and a database-down alert (AC-4, AC-5, AC-8).

Left out on purpose (proposal scope): Keycloak, Schema Registry, Control Center, pgAdmin,
mission-control and the LGTM components have no tiles; no new application metrics; no change to
existing thresholds. The consumer-lag threshold (1000 records for 5 min) is provisional. The
exporters log in as the existing database superusers, a dev-stack shortcut recorded in the design.

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | no contract touched |
| P-02 | Specification before code, generated models only | N/A | no API models |
| P-03 | Never edit generated code | PASS | only hand-written JSON/YAML/Alloy/test/script files |
| P-04 | Contracts evolve compatibly | N/A | no contract; existing dashboard uids, panel ids and rule uids unchanged |
| P-05 | Every state change is recorded in the event log | N/A | no domain state |
| P-06 | Kafka only through the transactional outbox | N/A | nothing is published; kafka-exporter reads metadata and committed offsets, joins no group |
| P-07 | Schema changes through new Liquibase changesets | N/A | no schema change |
| P-08 | Concurrency and idempotency are explicit | N/A | no write path |
| P-09 | Commands and queries stay separate | N/A | no API |
| P-10 | State transitions go through the state machine and task pipeline | N/A | no transitions |
| P-11 | Layering and conventions | PASS | test support in `org.example.oms.testsupport`, Grafana tests in `org.example.oms.integration`; `DashboardMetricCoverageTest` is untagged and starts no container (TestTierGuard passed in `./gradlew test`) |
| P-12 | Jackson 3 only | PASS | `tools.jackson.databind` in the new tests |
| P-13 | Errors and validation follow the framework specs | N/A | no error responses |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | T-2/T-3/T-4/T-8 ran red before the change (tasks.md Notes); live ACs proven by the scripted checks above |
| P-15 | Observability | PASS | the ticket is observability; two alerts with runbooks |
| P-16 | Security | PASS | R09 warned on `POSTGRES_PASSWORD: ${POSTGRES_PASSWORD:-changeme}` and the replica twin in the `alloy` service: environment variables with the same dev defaults the `postgres` services already use; nothing in the Alloy file |
| P-17 | Simplicity and dependencies | PASS | `oms-core/build.gradle` only declares test inputs (T-14). R10 warned on docker-compose.yml: one new pinned image, `danielqsj/kafka-exporter:v1.9.0`, recorded with its rejected alternatives in design.md ("Changed during implementation (T-9)"); no library added |
| P-18 | Modules build standalone | PASS | no build dependency; `SourceMeters` reads sibling sources as test data |
| P-19 | Documentation follows behaviour | PASS | observability.md, local-docker-stack.md, log.md updated |

## Independent Review

The spec-reviewer agent judged the goal **MET** (every AC proven) and raised six findings:
1. **major, fixed**: the coverage check could stay up to date after a dashboard or meter change,
   because oms-core's `test` task did not declare `grafana/` or the other services' sources as
   inputs. T-14 declares both on `test` and `integrationTest`. Checked: a probe line in
   `oms-price-service`'s `PriceMetrics.java` and a whitespace edit to a dashboard each made `:test`
   execute; after reverting, it ran once and then reported UP-TO-DATE.
2. **major, rejected after a check**: "the Kafka tile may stay UP while kafka-exporter runs and the
   broker is down" (cached metadata). Tested on 2026-12-16 with only the broker stopped and the
   exporter running: the exporter's scrape fails (`up{service_name="kafka"}` = 0), `kafka_brokers`
   disappears and the Kafka tile query returns 0 (DOWN). Not added to the monitoring check, because
   stopping the broker disturbs every service, and AC-2 asks for one service and one database.
3. **minor, fixed**: the alerts-table wording of `oms-database-down` now says the latest `pg_up`.
4. **minor, fixed**: the live-check transcripts are stored in `live-checks/` and cited above.
5. **minor, fixed**: design.md's §1 lead-in, Decision 1 and P-17 row now match the `kafka-exporter`
   container.
6. **minor, fixed (documented)**: the slot-lag panel goes empty once the replica has been down for
   more than 7 days; observability.md says so and points to "Replication slot active".

## Automated Evidence

`evidence/last-run.json`: ran 2026-12-17T05:54:59Z, result **pass**, modules oms-core and
oms-knowledge-base, fingerprint `ce9d8fe36e573630` (after the T-14 build.gradle change).
- Policy check: PASS, no errors; warnings R09 ×2 and R10 ×2, reviewed under P-16 and P-17 above.
- oms-core `./gradlew check`: exit 0 after 844 s, a full run (BUILD SUCCESSFUL in 14m 3s: every
  unit and integration test, no failure; `evidence/oms-core-1.log`).
- oms-knowledge-base: okf-check, okf-check tests, check-kb-refs, docs-check and docs-check tests
  all exit 0.

## Follow-ups

- Choose a real consumer-lag threshold once load runs show normal lag (the 1000 records are
  provisional), together with the provisional SLA limits.
- A dedicated read-only monitoring login (`pg_monitor`) for the exporters when the Cozystack
  deployment is designed.
- The developer cockpit's `scrape` tiles still need an ops token (existing SPEC-0098 follow-up),
  unrelated but adjacent.

## Verdict

Verdict: GOAL MET
