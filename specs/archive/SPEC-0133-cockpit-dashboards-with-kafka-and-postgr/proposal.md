# Proposal — SPEC-0133: Cockpit dashboards with Kafka and Postgres coverage

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The three provisioned dashboards ("OMS Overview", "OMS Services", "OMS Pipeline", SPEC-0038 /
SPEC-0082, see `oms-knowledge-base/infrastructure/observability.md`) are built around oms-core's
order flow. An operator who opens "OMS Overview" cannot tell at a glance whether every service and
every piece of infrastructure is up: there is no per-service health view, and the only liveness
signal is the "OMS core metrics absent" alert for oms-core alone.

Coverage is uneven. Comparing the metric names in Mimir and the meters registered in code with the
dashboard queries on 2026-12-16 shows OMS metrics that no panel reads:
`oms_api_authentication_failures`, `oms_event_log_sampled`, `oms_outbox_drains`, `oms_limits_*`
(account lock, open exposure), `oms_price_requests`, `oms_price_provider_budget_remaining`,
`oms_replica_heartbeat_failures`, `oms_retention_failures`, `oms_retention_partitions_dropped`,
`oms_streaming_subscriber_overflow`, and every `simulator_*` counter of the exchange simulator.

Kafka is seen only from inside each client: "OMS Services" shows
`kafka_consumer_fetch_manager_records_lag`, which is reported by a consumer only while it is
running and polling. A consumer group that has stopped, crashed or is stuck in a rebalance reports
nothing, which is exactly when lag matters. There is no broker-side view of consumer-group lag,
topics or partitions.

Postgres has no coverage at all beyond oms-core's Hikari pool and repository timings: nothing shows
whether the primary or the archive/query replica (`postgres-replica`, a logical replica, SPEC-0052 /
SPEC-0021) is up, how busy they are, or how far the replica's logical replication slot lags behind
the primary. The only replication figure is `oms_query_replication_lag`, the application-level
heartbeat age read by oms-query, which goes blank (NaN) when oms-query is down or the replica cannot
be read.

Doing nothing leaves outages of the simulator, price service, streaming service, Kafka consumers or
either database to be found by users instead of by the dashboards and alerts.

## What Changes

- "OMS Overview" opens with a **cockpit row**: one health tile per OMS service (oms-core, oms-query,
  oms-streaming-service, oms-exchange-simulator, oms-price-service) and per infrastructure
  component (Kafka broker, Postgres primary, Postgres replica), green when it is reporting and red
  when it is not, plus headline tiles (order rate, SLA p99, outbox backlog, max consumer-group lag,
  replication lag, dead letters).
- Broker-side Kafka metrics (consumer-group lag per group/topic/partition, topic offsets, partition
  and broker counts) are collected into Mimir and shown on a dashboard.
- Postgres metrics for the primary and the replica (up, connections, transactions, deadlocks,
  database size, cache hit ratio, replication slot and subscription state) are collected into Mimir
  and shown on a dashboard, with database-side replication lag next to the existing heartbeat lag.
- Every OMS metric family registered in code is read by at least one dashboard panel; a coverage
  check enforces this.
- New alert rules: Kafka consumer-group lag sustained above a threshold, and a database
  (primary or replica) not reachable. Each has a runbook section.
- `infrastructure/observability.md` documents the new panels, metrics, alerts and runbooks.

No contract, data or API change. Not breaking.

## Scope

### In scope

- The cockpit row on "OMS Overview" and the coverage of the OMS metrics listed under Why.
- Collection of broker-side Kafka metrics and Postgres primary/replica metrics into Mimir, through
  the existing telemetry path (Alloy → Mimir), configured in the root `docker-compose.yml` and
  `oms-core/alloy-config.alloy`.
- Dashboard panels for Kafka and Postgres (on existing dashboards or a new provisioned one; the
  design decides).
- The two new alert rules above and their runbooks.
- Extending `dashboard-panel-check.ps1` (and the smoke test if needed) to the new panels, and a
  metric-coverage check.

### Out of scope

- Keycloak, pgAdmin, Schema Registry, Control Center, mission-control and the LGTM components
  themselves (Grafana, Loki, Tempo, Mimir, Alloy): no health tiles or panels for them.
- New application metrics in the services. This ticket shows what is already measured, plus what
  the Kafka and Postgres exporters provide.
- Tuning the provisional SLA limits or changing existing alert thresholds.
- Kubernetes / Cozystack monitoring.
- Log-based or trace-based panels beyond what the dashboards already have.

## Acceptance Criteria

- **AC-1** — Given the compose stack running with ordinary traffic, when the "OMS Overview"
  dashboard is loaded, then its first row holds one health tile for each of oms-core, oms-query,
  oms-streaming-service, oms-exchange-simulator, oms-price-service, Kafka broker, Postgres primary
  and Postgres replica, and each tile's query returns 1 (healthy).
- **AC-2** — Given the stack running, when one service container (oms-exchange-simulator) or one
  database container (postgres-replica) is stopped, then within 2 minutes that component's health
  tile query returns 0 (not an empty result) while the other tiles still return 1; after it is
  started again the tile returns 1 within 2 minutes.
- **AC-3** — Given a consumer group of an OMS service, when that service is stopped and messages
  are produced to a topic the group consumes, then a broker-side consumer-group lag series for that
  group and topic is in Mimir with a value greater than 0, and the Kafka lag panel shows it.
- **AC-4** — Given the stack running, when the Postgres panels are queried, then connections,
  transactions per second, deadlocks, database size and cache hit ratio return data for both the
  primary and the replica, distinguishable by a label.
- **AC-5** — Given the replica subscribed to the primary, when the replication panels are queried,
  then the primary's replication slot lag (bytes) and the application heartbeat lag
  (`oms_query_replication_lag`) both return data; when postgres-replica is stopped and orders are
  written, the slot lag grows above its value before the stop.
- **AC-6** — Given the source tree, when the metric-coverage check runs, then it exits 0 only if
  every metric registered in code by oms-core, oms-streaming-service, oms-exchange-simulator,
  oms-price-service and oms-kafka-errors (the `oms.*`, `simulator.*` and `kafka.dead.letters*`
  meter names) is read by at least one provisioned dashboard query or is on an explicit,
  commented exclusion list; it exits non-zero and names the metric when one is not.
- **AC-7** — Given the stack after `lgtm-smoke-test.ps1`, when `dashboard-panel-check.ps1` runs,
  then it reports no FAIL and no EMPTY panel outside its may-be-empty list, the new panels included,
  and exits 0.
- **AC-8** — Given the alert provisioning, when Grafana starts, then rules for sustained Kafka
  consumer-group lag and for an unreachable Postgres primary or replica are loaded in the OMS
  folder; when postgres-replica is stopped for longer than the rule's pending period, the
  database rule fires and a notification reaches `alert-sink`.
- **AC-9** — Given the knowledge base, when the okf checker and docs checks run, then they pass and
  `infrastructure/observability.md` describes the cockpit row, the Kafka and Postgres metrics and
  panels, and has a runbook section for each new alert.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-core (dashboards, alert rules, Alloy config, scripts under `oms-core/`), oms-knowledge-base; plus the root `docker-compose.yml` (no module) |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none; a read-only monitoring login on the primary and replica may be needed (design decides) |
| Events / Kafka topics | none; the Kafka exporter only reads offsets and metadata |
| Consumers (oms-ui, downstream) | none; Grafana users see changed and new dashboards |
| Knowledge base | `infrastructure/observability.md` (metrics, dashboards, alerts, runbooks); `infrastructure/` Docker stack page if compose services change |

## Open Questions

- [resolved] Which components get a health tile? → assumption: the five OMS service instances in
  Mimir's `service_name` (oms-core, oms-query, oms-streaming-service, oms-exchange-simulator,
  oms-price-service) plus Kafka broker, Postgres primary and Postgres replica; oms-ui, Keycloak and
  tooling containers are left out. Cheap to extend.
- [resolved] Should Kafka and Postgres metrics come from extra exporter containers or from Alloy's
  built-in exporters? → assumption: the design picks; the requirement is only that they land in
  Mimir through the existing stack with no new datastore.
- [resolved] Does "monitor replication lag" mean an alert as well as a panel? → assumption: yes for
  an unreachable database and sustained consumer lag (AC-8); the existing "OMS query replica
  lagging" rule stays the replication-lag alert, unchanged.
- [resolved] Alert thresholds for consumer lag → assumption: provisional values chosen in the
  design and documented as provisional, like the SLA limits.
