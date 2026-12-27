# Design — SPEC-0133: Cockpit dashboards with Kafka and Postgres coverage

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

Telemetry today (SPEC-0032/0033, `oms-knowledge-base/infrastructure/observability.md`):

- The five Spring service instances (oms-core, oms-query, oms-streaming-service,
  oms-exchange-simulator, oms-price-service) push metrics over OTLP every 15 s
  (`management.otlp.metrics.export.step: 15s`) to Alloy, which forwards them to Mimir's OTLP
  endpoint. Every series carries `service_name`. All five push `process_uptime` and `jvm_info`
  (checked in Mimir on 2026-12-16).
- `oms-core/alloy-config.alloy` has only the OTLP receiver/exporters and container-log tailing.
  Nothing scrapes anything: there are no Kafka broker or Postgres metrics in Mimir.
- Dashboards: `oms-core/grafana/dashboards/{oms-overview,oms-services,oms-pipeline}.json`,
  provisioned read-only by `oms-core/grafana/provisioning/dashboards/oms.yml`. All queries use the
  datasource uids `oms-mimir`, `oms-loki`, `oms-tempo`.
- Alert rules: `oms-core/grafana/provisioning/alerting/oms-rules.yml` (SPEC-0100), each with query
  `A` on Mimir and a threshold `C`; runbooks in `observability.md` → "Runbooks".
- Tests that guard them (the closest examples this change extends):
  - `oms-core/src/test/java/org/example/oms/integration/GrafanaDashboardsTest.java`: dashboard
    uids, datasources, and every `oms_*` name in a Mimir query is a meter of oms-core
    (`testsupport/KnownMeters`).
  - `AlertRulesProvisioningTest` (rule uids `RULE_UIDS`, known metrics, routing, annotations and
    panel links), `AlertRuleEvaluationTest` (promtool unit tests from
    `src/test/resources/alerting/rule-tests.yml`), `AlertingProvisioningContainerTest` (Grafana
    loads the files).
  - Live: `oms-core/scripts/dashboard-panel-check.ps1` (every panel query returns data; may-be-empty
    list) called by `lgtm-smoke-test.ps1`.
- Databases (root `docker-compose.yml`): `postgres` (primary, db `postgres`, `wal_level=logical`)
  and `postgres-replica` (db `oms_replica`), a **logical** subscriber of the primary
  (SPEC-0052/SPEC-0021). The slot lives on the primary. `oms_query_replication_lag` (oms-query,
  `ReplicationLagMetrics`) is the application heartbeat age in ms.
- Kafka: single broker `broker:29092` (in-network). Consumer groups: `orders-group` (oms-core),
  `exchange-simulator`, `streaming-service-group`.
- Metric families registered in code but read by no panel (proposal → Why): `oms.api.authentication.failures`,
  `oms.event_log.sampled`, `oms.outbox.drains`, `oms.limits.*` (timers `oms.limits.account_lock`,
  `oms.limits.open_exposure`), `oms.price.requests`, `oms.price.provider.budget.remaining`,
  `oms.replica.heartbeat.failures`, `oms.retention.failures`, `oms.retention.partitions_dropped`,
  `oms.streaming.subscriber.overflow`, `simulator.*`; and, found by the source scan in T-3, `oms.admin.redrive`,
  `oms.projection.rebuild` and the `@Observed` timers `oms.order-place-processor.process` and
  `oms.execution-lifecycle-processor.process` (the Pipeline processor panels match only three processors).

## Approach

```mermaid
flowchart LR
  subgraph services [OMS services]
    S[oms-core / oms-query / streaming / simulator / price]
  end
  S -- OTLP 15s --> A[Alloy]
  A -- scrape :9308 --> KE[kafka-exporter] --> K[(broker)]
  A -- prometheus.exporter.postgres x2 --> P[(postgres)] & R[(postgres-replica)]
  A -- OTLP --> M[Mimir]
  A -- remote_write /api/v1/push --> M
  M --> G[Grafana: OMS Overview cockpit, OMS Infrastructure, alerts]
```

### 1. Collection (Alloy, compose)

`oms-core/alloy-config.alloy` gains Alloy's **built-in** Postgres exporter and a scrape of the
`kafka-exporter` container (as built; the Kafka part changed during implementation, see Decisions T-9):

```alloy
// Kafka: the kafka-exporter container (compose, danielqsj/kafka-exporter:v1.9.0, --kafka.server=broker:29092),
// not prometheus.exporter.kafka — see Decisions, "Changed during implementation (T-9)".

prometheus.exporter.postgres "primary" {
  data_source_names = [string.format("postgresql://%s:%s@postgres:5432/postgres?sslmode=disable",
    sys.env("POSTGRES_USER"), sys.env("POSTGRES_PASSWORD"))]
}

prometheus.exporter.postgres "replica" {
  data_source_names = [string.format("postgresql://%s:%s@postgres-replica:5432/oms_replica?sslmode=disable",
    sys.env("REPLICA_DB_USER"), sys.env("REPLICA_DB_PASSWORD"))]
}

// one service_name per component, like the OTLP series
discovery.relabel "kafka"            { targets = [{"__address__" = "kafka-exporter:9308"}]   rule { target_label = "service_name" replacement = "kafka" }  rule { target_label = "job" replacement = "integrations/kafka" } }
discovery.relabel "postgres"         { targets = prometheus.exporter.postgres.primary.targets  rule { target_label = "service_name" replacement = "postgres" } }
discovery.relabel "postgres_replica" { targets = prometheus.exporter.postgres.replica.targets  rule { target_label = "service_name" replacement = "postgres-replica" } }

prometheus.scrape "infrastructure" {
  targets         = array.concat(discovery.relabel.kafka.output, discovery.relabel.postgres.output,
                                 discovery.relabel.postgres_replica.output)
  scrape_interval = "15s"
  forward_to      = [prometheus.remote_write.mimir.receiver]
}

prometheus.remote_write "mimir" {
  endpoint { url = "http://mimir:9009/api/v1/push" }
}
```

Root `docker-compose.yml`, service `alloy`: add `environment` `POSTGRES_USER`,
`POSTGRES_PASSWORD`, `REPLICA_DB_USER`, `REPLICA_DB_PASSWORD` with the same `${…:-…}` defaults the
`postgres` / `postgres-replica` services use, and `depends_on` `broker`, `postgres`,
`postgres-replica` is **not** added (Alloy must keep running and report the component down when a
database or the broker is down). The comment above the service is updated.

Exporter metrics used (postgres_exporter / kafka_exporter names as embedded in Alloy; task 1 of the
plan confirms each name against the live exporter before any panel is written, and an observed
difference is recorded here under Decisions):

| Signal | Metric |
|---|---|
| DB up | `pg_up` |
| connections | `pg_stat_database_numbackends{datname}` |
| transactions/s | `pg_stat_database_xact_commit`, `pg_stat_database_xact_rollback` |
| deadlocks | `pg_stat_database_deadlocks` |
| size | `pg_database_size_bytes` |
| cache hit ratio | `pg_stat_database_blks_hit`, `pg_stat_database_blks_read` |
| slot lag (primary) | `pg_replication_slot_slot_current_wal_lsn - pg_replication_slot_slot_confirmed_flush_lsn` (bytes), `pg_replication_slot_slot_is_active` |
| Kafka up | `kafka_brokers` |
| consumer-group lag | `kafka_consumergroup_lag{consumergroup,topic,partition}` (kafka-exporter container; checked in Mimir 2026-12-16) |
| topics | `kafka_topic_partitions`, `kafka_topic_partition_current_offset` |

### 2. Cockpit row on "OMS Overview"

A new first row titled **Cockpit** (a `row` panel at `gridPos.y = 0`, not collapsed; existing
panels shift down). Eight `stat` health tiles, each with value mappings `1 → UP` (green) and
`0 → DOWN` (red), `instant: true`:

| Tile | Query |
|---|---|
| oms-core, oms-query, oms-streaming-service, oms-exchange-simulator, oms-price-service | `max(last_over_time(process_uptime{service_name="<svc>"}[1m])) > bool 0 or on() vector(0)` |
| Kafka broker | `max(last_over_time(kafka_brokers{service_name="kafka"}[1m])) > bool 0 or on() vector(0)` |
| Postgres primary | `max(last_over_time(pg_up{service_name="postgres"}[1m])) or on() vector(0)` |
| Postgres replica | `max(last_over_time(pg_up{service_name="postgres-replica"}[1m])) or on() vector(0)` |

A stopped service stops pushing, so its last sample falls out of the 1-minute window and the tile
reads 0 within ~75 s (AC-2's 2 min). `pg_up` turns 0 at the next scrape when a database is
unreachable; Kafka's exporter fails its scrape when the broker is gone, so `kafka_brokers`
disappears and the tile reads 0.

Second line of the row: six headline `stat` tiles — Orders / s (`sum(rate(oms_order_events{event="NEW_ORDER"…}))`
using the existing event label values), Time to ack p99, Outbox pending, Max consumer-group lag
(`max(sum by (consumergroup, topic) (kafka_consumergroup_lag{service_name="kafka", consumergroup!~"_confluent.*"}))`),
Replication lag (`max(oms_query_replication_lag{service_name="oms-query"})`, ms), Dead letters
(5 min). Each tile links to the dashboard that explains it.

### 3. New dashboard "OMS Infrastructure" (`oms-infrastructure.json`, uid `oms-infrastructure`)

Rows (not collapsed):
- **Kafka**: broker up, consumer-group lag by group and topic (timeseries), lag by partition
  (table), messages in / s per topic (`rate(kafka_topic_partition_current_offset)` summed by
  topic), partitions per topic.
- **Postgres**: one panel per signal above, each with `service_name` in the legend so primary and
  replica are told apart (AC-4): up, connections, commits and rollbacks / s, deadlocks, database
  size, cache hit ratio.
- **Replication**: slot lag in bytes and slot active (primary), application heartbeat lag
  (`oms_query_replication_lag`), replica heartbeat failures (`oms_replica_heartbeat_failures`).

### 4. Remaining OMS metric coverage

- "OMS Overview", new row **Services** after the existing panels: exchange simulator activity
  (`simulator_orders_received`, `simulator_acks`, `simulator_executions`, `simulator_rejects`,
  `simulator_cancels`, `simulator_cancel_rejects`, `simulator_replaces`,
  `simulator_reference_price_lookups`, rate by name), price service (`oms_price_requests` rate by
  its labels, `oms_price_provider_budget_remaining`), streaming subscriber overflow
  (`oms_streaming_subscriber_overflow`), API authentication failures
  (`oms_api_authentication_failures`), admin redrives (`oms_admin_redrive`) and projection rebuilds
  (`oms_projection_rebuild`).
- "OMS Overview", existing health area: the Retention panel gains `oms_retention_failures` and
  `oms_retention_partitions_dropped`; the event-log panel gains `oms_event_log_sampled`.
- "OMS Pipeline": the two Processors panels' `__name__` regex covers all five processors
  (`order_create|order_place|order_lifecycle|execution|execution_lifecycle`); row Tasks gains "Limit checks p95" (`oms_limits_account_lock`,
  `oms_limits_open_exposure`); row Publish gains "Outbox drains / s" (`oms_outbox_drains`).

Exact label sets for each panel are taken from the meter registrations when the panel is written.

### 5. Alert rules (`oms-rules.yml`, group as the existing ones, folder OMS)

| uid | query A | C | for | severity |
|---|---|---|---|---|
| `oms-kafka-consumer-lag` | `max by (consumergroup, topic) (sum by (consumergroup, topic) (kafka_consumergroup_lag{service_name="kafka", consumergroup!~"_confluent.*"}))` | `> 1000` | 5m | warning |
| `oms-database-down` | `min by (service_name) (last_over_time(pg_up{service_name=~"postgres\|postgres-replica"}[1m]))` | `< 1` | 1m | critical |

Thresholds are provisional, documented as such. Each carries the same annotations as the existing
rules (summary, description, `runbook_url` to its new runbook section, dashboard/panel link to
"OMS Infrastructure").

### 6. Checks

- `GrafanaDashboardsTest`: `EXPECTED` gains `oms-infrastructure.json`; `targets()` also descends
  into `row.panels` (defensive for collapsed rows). `everyOmsMetricInTheDashboardsExists` widens
  its known set from oms-core's meters to `KnownMeters.of(registry) ∪ SourceMeters.names()`
  (below), and its pattern to `oms_|simulator_|kafka_dead_letters`. A new test
  `cockpitRowHasOneHealthTilePerComponent` asserts the first row of `oms-overview` is titled
  "Cockpit" and holds exactly the eight health tiles of §2 with their `service_name`s and 0/1
  value mappings.
- New `org.example.oms.testsupport.SourceMeters`: scans `../oms-core`, `../oms-streaming-service`,
  `../oms-exchange-simulator`, `../oms-price-service`, `../oms-kafka-errors` `src/main/java/**`
  for meter-name string literals passed to Micrometer registrations
  (`Counter|Timer|Gauge|DistributionSummary|LongTaskTimer|FunctionCounter|TimeGauge .builder("…")`,
  `registry.counter|timer|gauge|summary("…")`, `@Timed("…")`, `@Observed(name = "…")`, and string
  constants those calls reference) and returns their Prometheus names. A unit test with fixture
  sources (`src/test/resources/fixtures/meters/`) pins its parsing.
- New `DashboardMetricCoverageTest` (unit, no Spring, no Docker): every name from `SourceMeters`
  (prefixes `oms_`, `simulator_`, `kafka_dead_letters`) is matched by at least one Mimir query in
  `grafana/dashboards/*.json`, as the name or its `_bucket|_count|_sum|_max` / `_active*` variants,
  unless listed in `EXCLUDED` (a `Map<String, String>` name → reason). Fails naming the uncovered
  metrics. A second test feeds it a fixture dashboard missing one metric and asserts that metric
  is reported.
- `AlertRulesProvisioningTest`: `RULE_UIDS` gains the two uids. Exporter metrics are not Micrometer
  meters, so a pinned `EXPORTER_METRICS` set (the table in §1, plus `up`) is added to the known set
  for both dashboards and rules; the live panel check proves they exist.
- `rule-tests.yml`: promtool cases for both rules (quiet below threshold, pending, firing; database
  rule also fires on 0 for one of two series and stays quiet at 1).
- `dashboard-panel-check.ps1`: reads every `*.json` in the folder already; `$MayBeEmpty` gains the
  new rare-event panels (API authentication failures, Streaming subscriber overflow, Retention
  failures, Deadlocks, Simulator rejects if separate). It also descends into `row.panels`.
- New `oms-core/scripts/infrastructure-monitoring-check.ps1` (live, compose stack up), results
  labelled `S133-AC-n`:
  1. all eight health tiles read 1 (AC-1);
  2. stop `exchange-simulator`: its tile reads 0 within 120 s, the others 1; start it, back to 1
     within 120 s (AC-2, service);
  3. stop `exchange-simulator` again, send 20 orders through oms-core (`Get-OmsAuthHeader`, as
     `lgtm-smoke-test.ps1`): `kafka_consumergroup_lag{consumergroup="exchange-simulator"}` summed
     > 0 and the lag panel query returns it; restart (AC-3);
  4. the Postgres panel queries return series for both `service_name`s (AC-4);
  5. slot lag and `oms_query_replication_lag` return data; stop `postgres-replica`, send orders,
     slot lag rises above the value read before the stop (AC-5);
  6. with the replica still stopped: its tile reads 0 within 120 s (AC-2, database), the
     `oms-database-down` rule becomes Firing and `alert-sink` logs a FIRING POST naming it
     (AC-8); start the replica, tile back to 1.
  It always restarts what it stopped (`finally`). Exit 0 only if every line passes.

## Contract Changes

None — no OpenAPI, Avro or service API changes; dashboards, alert rules and Alloy config only.

## Data & Persistence

None — no table, entity or Liquibase change. The exporters connect with the existing database
users from the environment and only read statistics views (`pg_stat_database`,
`pg_replication_slots`, `pg_database_size`).

## Events & Messaging

None — no events, outbox messages or topics. The Kafka exporter reads cluster metadata and
committed consumer-group offsets; it joins no group and commits nothing.

## Domain, State & Orchestration

None — no state machine, task pipeline or validation change.

## Alternatives & Decisions

- **Decision — Alloy's built-in `prometheus.exporter.kafka` / `prometheus.exporter.postgres`** (Kafka part
  superseded during implementation by the `kafka-exporter` container, see "Changed during implementation (T-9)").
  Alternatives: separate `danielqsj/kafka-exporter` and `prometheuscommunity/postgres-exporter`
  containers scraped by Alloy; or new application metrics computing lag in oms-core. Rejected:
  extra containers are two more images to pin, start and monitor for the same code Alloy already
  embeds (P-17); lag computed in a service disappears when that service is down, which is exactly
  the blind spot the ticket fixes. Consequence: one new Alloy pipeline (scrape + remote_write),
  no new dependency or image.
- **Decision — liveness from `process_uptime` freshness, not `up` or health endpoints.**
  Alternative: Alloy scraping each service's `/actuator/health`. Rejected: the services are
  deliberately not scraped (SPEC-0033), oms-core's API needs auth, and host-native runs would need
  different targets. Freshness of a metric every service already pushes works for compose and
  host-native runs alike.
- **Decision — a new "OMS Infrastructure" dashboard** rather than Kafka/Postgres rows on
  "OMS Services". "OMS Services" is templated by `$service_name` over the Spring services; broker
  and database panels do not fit that variable. The cockpit on "OMS Overview" links to it.
- **Decision — database-side replication lag from the primary's logical slot.** Alternative:
  `pg_stat_subscription` on the replica. Rejected: not a default postgres_exporter collector (it
  would need custom queries), and the slot view also shows WAL retained while the replica is down,
  which is the risk named in compose (`max_slot_wal_keep_size`).
- **Decision — coverage check as a source scan in an oms-core unit test** (`SourceMeters`).
  Alternative: query Mimir for metric names (needs the live stack, and misses meters that have not
  fired yet); or a Node tool under `tools/`. Rejected: the dashboards live in oms-core and its
  `./gradlew check` is the verify gate; the scan reads sibling sources as test data only and adds
  no build dependency (P-18).
- **Decision — monitoring connects as the existing Postgres users** rather than a dedicated
  `pg_monitor` login. A dedicated login needs a migration on both databases for a dev stack whose
  only users are already superusers; credentials still come only from the environment (P-16).
  Revisit with the Cozystack deployment.

- **Changed during implementation (T-1): consumer-group lag metric name.** Alloy v1.21.3's embedded
  kafka_exporter publishes lag as `kafka_consumergroup_uncommitted_offsets` (with `_sum`), not
  `kafka_consumergroup_lag`; confirmed in Mimir. Control Center's own `_confluent-*` groups are also
  listed, so every lag query and the lag alert filter `consumergroup!~"_confluent.*"`. Slot lag is
  `pg_replication_slot_slot_current_wal_lsn - on(slot_name) pg_replication_slot_slot_confirmed_flush_lsn`;
  all other names in the §1 table were confirmed as written.

- **Changed during implementation (T-9): Kafka metrics from a `kafka-exporter` container, not
  Alloy's built-in `prometheus.exporter.kafka`.** After a Docker restart Alloy started before the
  broker, and the built-in Kafka exporter failed Alloy's whole initial config load (`could not
  instantiate kafka lag exporter … no such host`): Alloy crash-looped 36 times and no OTLP traces,
  logs or metrics reached the stack meanwhile. That contradicts this design's premise that Alloy
  reports a down component as down. The Postgres exporter connects lazily and stays built in.
  Kafka is now scraped from `danielqsj/kafka-exporter:v1.9.0` (compose service `kafka-exporter`,
  in-network :9308, `restart: unless-stopped`), which isolates a broker outage to that container.
  Checked: with the broker stopped and Alloy restarted, Alloy stays up, OTLP keeps arriving and the
  Kafka tile reads 0. This adds one pinned image, against Decision 1's preference (P-17): the
  alternatives were `depends_on: broker` (Alloy, and with it all telemetry, would not start
  without Kafka) or accepting the crash loop, both worse. The metric is upstream's
  `kafka_consumergroup_lag`, which replaces `kafka_consumergroup_uncommitted_offsets` in every
  query, rule, test and page; the scrape sets `job="integrations/kafka"` like the Postgres targets.

- **Changed during implementation (T-10): slot lag while the replica is down.** The live check showed
  that postgres_exporter reports `pg_replication_slot_slot_confirmed_flush_lsn` only for an active
  slot, so the slot-lag query went empty exactly when the replica was down (Postgres itself showed
  10672 bytes of lag). An inactive slot's confirmed LSN does not move, so the panel now subtracts
  `last_over_time(pg_replication_slot_slot_confirmed_flush_lsn[7d])`; checked in Mimir at a time
  the replica was stopped (5984 bytes and growing).

## Risks & Mitigations

- **Exporter metric names differ from the table** (exporter version embedded in Alloy v1.21.3).
  Plan task 1 queries Mimir for each name after Alloy is reconfigured; the design is amended
  before panels are written.
- **Consumer groups without committed offsets do not appear** in `kafka_consumergroup_lag`. All
  three OMS groups commit; AC-3 is checked live on `exchange-simulator`.
- **A stopped replica makes the primary retain WAL.** The check stops it only for a few minutes and
  always restarts it in `finally`; `max_slot_wal_keep_size=2GB` caps the worst case.
- **Health tile false positives on host-native runs** (no Alloy-to-Postgres path). The tiles read
  DOWN for components that are not running, which is correct; documented in `observability.md`.
- **Cardinality.** `kafka_consumergroup_lag` is per partition and `pg_stat_*` per database: a few
  hundred series at most on this stack.
- **Source scan misses a meter registered dynamically** (name built at runtime). The scanner also
  resolves `static final String` constants in the same file; anything else is caught by the
  existing live `everyOmsMetricInTheDashboardsExists` and the panel check. The fixture test pins
  what the scanner understands.

## Test Strategy

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit + e2e | GrafanaDashboardsTest#cockpitRowHasOneHealthTilePerComponent; infrastructure-monitoring-check.ps1 S133-AC-1 | first row "Cockpit" holds the eight tiles with their queries and 0/1 mappings; live, each reads 1 |
| AC-2 | e2e | infrastructure-monitoring-check.ps1 S133-AC-2 | stopped simulator and stopped replica each read 0 (not empty) within 120 s, others 1; back to 1 after start |
| AC-3 | e2e | infrastructure-monitoring-check.ps1 S133-AC-3 | with the simulator stopped and orders sent, `kafka_consumergroup_lag` for `exchange-simulator` > 0 and the lag panel query returns it |
| AC-4 | e2e | infrastructure-monitoring-check.ps1 S133-AC-4; dashboard-panel-check.ps1 | connections, tx/s, deadlocks, size, cache hit ratio return series for `service_name` postgres and postgres-replica |
| AC-5 | e2e | infrastructure-monitoring-check.ps1 S133-AC-5 | slot lag and heartbeat lag return data; slot lag rises while the replica is stopped and orders are written |
| AC-6 | unit | DashboardMetricCoverageTest#everyRegisteredMetricIsOnADashboard, #anUncoveredMetricIsNamed; SourceMeters test #parsesRegistrationForms | every source-registered metric is queried or excluded with a reason; a missing one is reported by name |
| AC-7 | e2e | dashboard-panel-check.ps1 (via lgtm-smoke-test.ps1) | no FAIL, no unexpected EMPTY, new dashboard included, exit 0 |
| AC-8 | integration + e2e | AlertRulesProvisioningTest#everyRuleUsesMimirAndIsRoutedToTheContactPoint (RULE_UIDS), AlertRuleEvaluationTest#rulesFireOnlyWhenTheirThresholdIsCrossed (new promtool cases), AlertingProvisioningContainerTest#rulesAreProvisionedReadOnlyInFolderOms; infrastructure-monitoring-check.ps1 S133-AC-8 | both rules load in folder OMS and fire only past threshold; live, stopping the replica fires `oms-database-down` and alert-sink receives it |
| AC-9 | unit (docs gates) | okf-check, check-kb-refs, docs-check (oms-knowledge-base verify) | observability.md documents cockpit, Kafka and Postgres metrics, dashboard, and runbooks `oms-kafka-consumer-lag`, `oms-database-down` |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | no contract touched |
| P-02 | Specification before code, generated models only | n/a | no API models; the dashboards and rules are themselves the specification, guarded by tests |
| P-03 | Never edit generated code | comply | only hand-written JSON/YAML/Alloy/test files |
| P-04 | Contracts evolve compatibly | n/a | no contract change; existing dashboard uids and rule uids kept |
| P-05 | Every state change is recorded in the event log | n/a | no domain state change |
| P-06 | Kafka only through the transactional outbox | n/a | nothing published; the exporter only reads metadata and offsets |
| P-07 | Schema changes through new Liquibase changesets | n/a | no schema change |
| P-08 | Concurrency and idempotency are explicit | n/a | no write path |
| P-09 | Commands and queries stay separate | n/a | no API |
| P-10 | State transitions go through the state machine and task pipeline | n/a | no state transitions |
| P-11 | Layering and conventions | comply | test support in `org.example.oms.testsupport`, tests next to the existing Grafana tests in `org.example.oms.integration`; Jackson 3 for JSON |
| P-12 | Jackson 3 only | comply | new tests read JSON with `tools.jackson.databind` like GrafanaDashboardsTest |
| P-13 | Errors and validation follow the framework specs | n/a | no error responses or validation |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | coverage, cockpit and rule tests written before the dashboard/rule changes; live ACs in a scripted check (Test Strategy) |
| P-15 | Observability | comply | this ticket is observability: Kafka/Postgres metrics, health view, two alerts with runbooks |
| P-16 | Security | comply | DB credentials reach Alloy only from env vars with the compose defaults already used; nothing in the Alloy file |
| P-17 | Simplicity and dependencies | comply | no library; one new pinned image, `danielqsj/kafka-exporter:v1.9.0`, decided and justified in "Changed during implementation (T-9)"; Postgres through Alloy's built-in exporter; one new dashboard file; `oms-core/build.gradle` declares the dashboards and sibling sources as test inputs (T-14) |
| P-18 | Modules build standalone | comply | no build dependency added; `SourceMeters` reads sibling sources as test data only |
| P-19 | Documentation follows behaviour | comply | observability.md and local-docker-stack.md updated in this ticket |

## Knowledge Base Updates

- `oms-knowledge-base/infrastructure/observability.md`: Alloy section (exporters, remote write,
  `service_name` kafka / postgres / postgres-replica); Metrics (Kafka and Postgres metric table);
  Dashboards (Cockpit row, Services row, OMS Infrastructure); Alerts table and runbooks
  `oms-kafka-consumer-lag`, `oms-database-down`; Checking it (`infrastructure-monitoring-check.ps1`);
  resources list gains the new dashboard and script.
- `oms-knowledge-base/infrastructure/local-docker-stack.md`: Alloy now reads the database
  credentials and reaches broker and both databases.
- `oms-knowledge-base/log.md`: entry for SPEC-0133.
