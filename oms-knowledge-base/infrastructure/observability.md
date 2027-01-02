---
type: Architecture
title: "Observability"
description: "How to watch the OMS: how services send traces, logs and metrics to the Grafana LGTM stack, useful queries, the dashboards, and every alert rule with its runbook."
tags: [infrastructure, observability, telemetry, grafana, opentelemetry, logs, traces, metrics, alerting]
status: stable
updated: "2027-01-02T08:08:37Z"
generated: { by: claude-code/claude-opus-5-5, at: "2026-11-14T12:00:00Z" }
sources:
  - resource: "repo:docker-compose.yml"
  - resource: "repo:oms-core/alloy-config.alloy"
  - resource: "repo:oms-core/mimir-config.yml"
  - resource: "repo:oms-core/grafana/dashboards/oms-overview.json"
  - resource: "repo:oms-core/grafana/dashboards/oms-services.json"
  - resource: "repo:oms-core/grafana/dashboards/oms-pipeline.json"
  - resource: "repo:oms-core/grafana/dashboards/oms-infrastructure.json"
  - resource: "repo:oms-core/grafana/provisioning/alerting/oms-rules.yml"
  - resource: "repo:oms-core/grafana/provisioning/alerting/oms-contact-points.yml"
  - resource: "repo:oms-core/grafana/provisioning/alerting/oms-policies.yml"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/AlertRulesProvisioningTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/AlertRuleEvaluationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/AlertingProvisioningContainerTest.java"
  - resource: "repo:oms-core/scripts/dashboard-panel-check.ps1"
  - resource: "repo:oms-core/scripts/infrastructure-monitoring-check.ps1"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/DashboardMetricCoverageTest.java"
  - resource: "repo:oms-core/scripts/instrumentation-overhead.ps1"
  - resource: "repo:oms-core/scripts/lgtm-smoke-test.ps1"
  - resource: "repo:oms-core/src/main/resources/application.yml"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/limits/PreTradeLimitService.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/config/DatabaseTimeoutGuard.java"
relations:
  specifies:
    - /capabilities/monitoring-and-alerting.md
    - /capabilities/order-sla-monitoring.md
    - /capabilities/failure-recovery.md
---
# Observability

The OMS sends its traces, logs and metrics to one local Grafana stack: Tempo, Loki, Mimir and Grafana,
fed by the agent Grafana Alloy. How the code produces the telemetry is in
[Logging and Tracing](../architecture/patterns/logging-and-tracing.md).

```mermaid
flowchart LR
  core[oms-core] & query[oms-query] & stream[streaming-service] & sim[exchange-simulator] & price[price-service] -->|OTLP/HTTP 4318| alloy[Grafana Alloy]
  infra[infrastructure containers] -->|stdout via docker.sock| alloy
  alloy -->|scrape every 15 s| kexp[kafka-exporter] --> kafka[(Kafka broker)]
  alloy -->|built-in exporter, every 15 s| pg[(postgres, postgres-replica)]
  alloy --> tempo[(Tempo: traces)]
  alloy --> loki[(Loki: logs)]
  alloy --> mimir[(Mimir: metrics)]
  tempo & loki & mimir --> grafana[Grafana :3000]
  agents([AI assistants]) -->|MCP| gmcp[grafana-mcp :8096] --> grafana
```

## Where traces, logs and metrics go

oms-core (also as oms-query), the streaming service, the exchange simulator and the price service push
all three signals over OTLP/HTTP to Alloy.

- **Switch.** `OTLP_EXPORT_ENABLED` turns the export on; it is off by default and on in compose.
  `OTLP_ENDPOINT` is the address of Alloy: `http://alloy:4318` in compose, `http://localhost:4318` by
  default.
- **Metrics are pushed every 15 s.** No service has a Prometheus endpoint; `verifyNoPrometheus` in each
  service's `check` keeps the library out. `/actuator/metrics/{name}` shows the current value of a meter,
  also when export is off.
- **Alloy is the only agent.** It forwards to Tempo, Loki and Mimir, ships the stdout of the
  infrastructure containers to Loki, and scrapes [Kafka and Postgres](#kafka-and-postgres-metrics). The
  logs of the services arrive over OTLP. Alloy drops the stdout of `oms-core`, `streaming-service` and
  `exchange-simulator`, but not that of `oms-query`, `oms-core-2` and `price-service`, whose lines are
  therefore in Loki twice.
- **Reading `/actuator/metrics`** on oms-core and oms-query needs a
  token with the role `oms-ops` (`401` without a token, `403` without the role). `/actuator/health` and
  `/actuator/info` are open.

The [Knowledge Server](../tools/knowledge-server.md) can export to the same Alloy when it is started with
`OTLP_EXPORT_ENABLED=true`. It then sends to port 4318 of the host; with Docker Engine on Linux it
has to join the stack's network first ([Who can reach the ports](local-docker-stack.md#who-can-reach-the-ports)). Its `service.name` is `kb-server` and its
`service.namespace` is `knowledge-server`.

### Resource attributes and labels

Every signal says which service it comes from through these resource attributes:

| Attribute | Value | In Mimir |
|---|---|---|
| `service.name` | `oms-core`, `oms-query`, `oms-streaming-service`, `oms-exchange-simulator`, `oms-price-service` | label `service_name`; with the namespace also `job="oms/<service>"` |
| `service.namespace` | `oms` | label `service_namespace` |
| `deployment.environment` | `DEPLOYMENT_ENVIRONMENT`: `local` by default, `compose` in compose | label `deployment_environment` |
| `service.instance.id` (oms-core and oms-query) | `OMS_INSTANCE_ID`, else the environment variable `HOSTNAME` (in compose the container id) or `COMPUTERNAME`, else `oms-core` | label `instance` |

Mimir makes labels of the first three because `promote_otel_resource_attributes` in
`oms-core/mimir-config.yml` lists them. Loki also has the label `service_name`. Tempo keeps the attribute's own name:
`{ resource.service.name = "oms-core" }`.

## Logs

Loki (3100). Each line carries the MDC and, when it was logged inside a trace, the trace and span ids, so Grafana
jumps from a trace to its log lines. The way back has no link: search Tempo for the line's trace id. Query the
services by `service_name`, and the infrastructure containers by `compose_service`, their service name in
`docker-compose.yml`, for example `{compose_service="broker"}`.

oms-core logs one line at INFO or above per command (formats in
[Logging and Tracing](../architecture/patterns/logging-and-tracing.md#one-line-per-command-spec-0141)),
and every line logged while a command is processed carries `commandType`, and `orderId`, `commandId` and
`correlationId` once the command has them. They are structured metadata in Loki, so they are filtered after the stream selector:

| To find | Query |
|---|---|
| what happened to an order | `{service_name="oms-core"} \| orderId="<id>"` |
| one command, every attempt | `{service_name="oms-core"} \| commandId="<id>"` |
| a business flow | `{service_name="oms-core"} \| correlationId="<id>"` |
| refused fills | `{service_name="oms-core"} \| commandType="ExecutionCreateCmd" \|= " refused: "` |
| the commands as JSON | `{service_name="oms-core"} \| scope_name="oms.command.payload"` |

The last one needs the payload logger, which `OMS_COMMAND_PAYLOAD_LOG=DEBUG` switches on. Compose sets
it; elsewhere it is off, because the payloads are client data.

## Traces

Tempo (3200, API only; OTLP arrives from Alloy inside the network). Sampling is 1.0 in compose and
0.1 by default elsewhere (`TRACING_SAMPLING_PROBABILITY`). HTTP and Kafka hops continue a trace (except the calls of the
simulator and oms-ui to the price service), and so does the transactional outbox: the trace id of a command finds what it published and what the
consumers did with it. The sampling decision of the flow's first span holds for all of it, so a caller that
sends a sampled `traceparent` with every request has all its commands and their publishes exported.
Commands of one flow that arrived separately have traces of their own; find them by `oms.correlation_id`.

The exchange simulator answers from its own engine thread. That thread runs each task in the context it was
submitted from, so the accept and the fills continue the trace of the order message they answer. One order
therefore gives one trace: create, publish, the venue's answers, their processing and the streaming
service's reads.

Inside oms-core, the entry span (HTTP server or Kafka consumer) of a command that reaches its processor holds:
- a processor span;
- a `pipeline <name>` span, with `oms.order_id`, `oms.correlation_id` and `oms.command_type`;
- one `task <name>` span per task reached.

Under `task ValidateOrderTask`, the pre-trade limit check adds two spans:
- `limits account-lock`: the `SELECT … FOR NO KEY UPDATE` on the account's `account_limit` row and its
  refresh, so it includes the wait for the row lock while another create of the same account holds it;
- `limits open-exposure`: the account's open-exposure sum.

Failures are ERROR spans. The relay's `outbox publish <topic>` span carries the same ids. Find a
whole flow with `{ span.oms.correlation_id = "<id>" }`, and a slow pipeline or task with `{ span.oms.pipeline
!= nil && duration > 100ms }`. Details:
[Logging and Tracing](../architecture/patterns/logging-and-tracing.md).

## Metrics

Mimir (9009, PromQL API under `/prometheus`). oms-core's order-flow metrics include
`oms_order_events{event}`, `oms_orders_by_state{state}`, `oms_executions_quantity_*{side}`, the SLA
histograms `oms_order_time_to_ack`, `oms_order_oms_processing_time`, `oms_order_market_round_trip`,
outbox pending, stuck and oldest-age gauges, and `oms_outbox_dwell{topic}`, each published row's time
from creation to the broker's acknowledgement ([Order SLA Monitoring](../capabilities/order-sla-monitoring.md)).
The SLA histograms are tagged `leg` and `venue`, and recorded after commit. Orders by
state are one grouped count every 15 s, reported only by the instance that holds the scheduler
leadership; the others report `NaN`.

### Held order trees and dropped messages

`oms_commands_held_keys` is the number of order trees held behind a dead-lettered command,
read the same way (`oms.commands.held-keys.refresh`, 15 s); an instance that has just written or released a
hold reports it too, until its next refresh. `oms_commands_consumed{outcome="held"}` counts the Kafka
commands that were held. oms-streaming-service counts the late order messages it drops in
`streaming_order_events_dropped{reason="late-version"}`.

### Pipeline and task metrics

These are the processing metrics:
- `oms_pipeline_*{oms_pipeline, outcome, oms_command_type, error}`: one per pipeline run;
- `oms_task_*{oms_pipeline, oms_task, outcome, error}`: one per task;
- `oms_outbox_publish_*{topic, oms_aggregate_type, error}`: one per outbox row sent;
- the processor timers `oms_order_create_processor_process_*`, `oms_order_place_processor_process_*`,
  `oms_order_lifecycle_processor_process_*`, `oms_execution_processor_process_*` and
  `oms_execution_lifecycle_processor_process_*`.

The two limit-check spans also record timers, the observations `oms.limits.account-lock` and
`oms.limits.open-exposure` (series `oms_limits_account_lock_*` and `oms_limits_open_exposure_*`),
with `error` set when the step throws and no account tag.

**Percentiles** need histogram buckets. The pipeline, task and outbox timers have them, and of the
processor timers those of create, lifecycle and fill (`percentiles-histogram` in `application.yml`). The
timers of placement, of fill corrections, of the two limit checks, and those of HTTP requests, the Kafka
listener and template, connections and repositories have only a count and a sum: read their mean, not a p95.

### End-of-day metrics

End of day and trading calendars:
- `oms_end_of_day_orders{step, venue}` and `oms_end_of_day_failures{step, venue}`: expiries and
  closes by step (`expire`, `close`) and venue (MIC); present at 0 from startup for every configured
  venue. Dashboards that sum by `step` are unchanged;
- `oms_end_of_day_skipped{step, venue}`: orders left for the next run because they are held behind a
  dead-lettered command, present at 0 likewise;
- `oms_trading_calendar_unknown_venue{venue}`: orders naming a venue without a calendar, which
  fell back to the default venue (`venue` is the MIC, or `OTHER` when the value does not look like one);
- `oms_trading_calendar_coverage_days{venue}`: days of holiday data left in a venue's calendar, for
  venues with `holidays-covered-until`; the alert `oms-calendar-coverage` fires below 30 days.

### Redrive and reconciliation metrics

Operator redrives:
- `oms_admin_redrive{kind, outcome}`: one per redrive call that reaches the service; `kind` is
  `OUTBOX` or `COMMAND`, `outcome` one of `REDRIVEN`, `NOT_FOUND`, `NOT_PARKED`, `NOT_REDRIVABLE`,
  `UNAVAILABLE`, `ERROR`;
- each call also writes one `[redrive]` log line (INFO when redriven, WARN otherwise) with
  `kind`, `target` (`outbox/<id>` or `<dlt topic>/<partition>/<offset>`), `outcome` and
  `principal`, also as the attributes `redrive.kind`, `redrive.target`, `redrive.outcome` and
  `principal`. Find who redrove what in Loki with `{service_name="oms-core"} |= "[redrive]"`;
- the lasting record is the `REDRIVE` row each call leaves in the
  [command log](../domain/model/command-log.md#redrive-rows): the log line is the quick
  way to it and goes when Loki's retention ends.

Event-log reconciliation, from the scheduler leader every 5 minutes:
- `oms_event_log_inconsistent` and `oms_event_log_gaps`: orders the latest run found whose row does not match
  their events, or whose versions have a gap; 0 on an instance that does not lead;
- `oms_event_log_covered`: orders whose versions were checked, every order that got an event;
- `oms_event_log_sampled`: orders compared with their latest snapshot.

Instrument sync, from the scheduler leader every hour:
- `oms_instrument_sync_runs{outcome}`: runs by how they ended. `APPLIED` and `UNCHANGED` are good; what `NO_LISTING`,
  `UNAVAILABLE`, `STALE`, `REFUSED` and `FAILED` mean, and what to do after a refusal, is in
  [Reference Data](../domain/model/reference-data.md#the-instrument-sync);
- `oms_instrument_sync_listing_age`: seconds since the price service downloaded the listing applied last; no value on an
  instance that does not lead or has applied none. The listing is downloaded daily, so more than two days means that
  the download or the sync fails. No alert watches it.

Timer values are in **milliseconds**, the OTLP registry's base unit, and so are their `le`
bounds. No metric carries an order id, a correlation id or another business id as a label.

### Kafka and Postgres metrics

The broker and the databases do not speak OTLP. Alloy scrapes two exporters every
15 s and remote-writes the samples to Mimir: the `kafka-exporter` container
(`danielqsj/kafka-exporter`, in-network on 9308) and its own built-in Postgres exporter
(`prometheus.exporter.postgres`, the embedded postgres_exporter). Kafka has a container of its own
because Alloy's built-in Kafka exporter fails Alloy's whole startup when the broker is unreachable,
which stopped every OTLP signal with it; the Postgres exporter connects lazily and reports a database
it cannot reach as `pg_up = 0`. The samples are written to Mimir
(`/api/v1/push`), with `service_name` `kafka`, `postgres` or `postgres-replica`. Alloy reads the database credentials
from its own environment (`POSTGRES_USER`, `POSTGRES_PASSWORD`, `REPLICA_DB_USER`,
`REPLICA_DB_PASSWORD`, with the same compose defaults as the databases) and logs in as those users;
there is no read-only monitoring login. The series the
dashboards and alerts use:
- Kafka: `kafka_brokers`; consumer-group lag per group, topic and partition as
  `kafka_consumergroup_lag`, measured on the broker from committed offsets, so a stopped consumer
  still shows its lag; `kafka_consumergroup_members`, `kafka_topic_partitions`,
  `kafka_topic_partition_current_offset`. Control Center's own `_confluent-*` groups are filtered out of
  the group panels and the lag alert, the internal `_*` topics out of the topic panels;
- Postgres, per server: `pg_up` (0 when the exporter cannot connect),
  `pg_stat_database_numbackends`, `_xact_commit`, `_xact_rollback`, `_deadlocks`, `_blks_hit`,
  `_blks_read`, `pg_database_size_bytes`;
- replication, on the primary: the archive replica is a logical subscriber, so its lag is the
  primary's slot: `pg_replication_slot_slot_current_wal_lsn` minus
  `pg_replication_slot_slot_confirmed_flush_lsn` (bytes not yet confirmed; the primary keeps that
  WAL, up to `max_slot_wal_keep_size`), and `pg_replication_slot_slot_is_active`. The exporter
  reports the confirmed LSN only while the slot is active; while the replica is down it does not
  move, so the panel uses its last value of the past 7 days. A replica down for longer than 7 days
  leaves the slot-lag panel empty; "Replication slot active" still shows it. The application
  heartbeat lag `oms_query_replication_lag` (oms-query, milliseconds) stays the measure the query
  service's health uses.

A host-native run without Alloy reaching the containers has none of these series: the cockpit then
shows Kafka and Postgres as DOWN, which is what it sees.

## Dashboards

Provisioned read-only from `oms-core/grafana/dashboards/*.json` into the OMS folder. A p95 panel of a timer
without histogram buckets shows no value ([Percentiles](#pipeline-and-task-metrics)); these are marked *no value* below.
- **OMS Overview** (`oms-overview`):
  - the **Cockpit** row on top: one health tile per component, UP (green) or DOWN
    (red): the five service instances oms-core, oms-query, oms-streaming-service,
    oms-exchange-simulator and oms-price-service (UP while their `process_uptime` arrived in the last
    minute), the Kafka broker (`kafka_brokers`) and the Postgres primary and replica (`pg_up`). A
    stopped component reads DOWN within about 75 s, never an empty tile. Below them six headline tiles:
    orders per second, time-to-ack p99, outbox backlog, the largest consumer-group lag, replication
    lag and dead letters in 5 min, each linking to the dashboard that explains it;
  - order events per second, orders by state, fills and filled quantity by side;
  - commands consumed, SLA latency p99, outbox health, end of day, warnings and errors;
  - health panels: leadership held, event-log gaps and inconsistencies, command-log
    write failures and retention;
  - for the alert rules: query replication lag, dead letters by service (5 min),
    trading calendar coverage, and unknown venues and pre-trade data refusals (15 min);
  - the instrument sync: its runs by outcome (24 h) and the age of the listing it last applied;
  - orders sampled and covered by the event-log reconciler, retention failures and dropped
    partitions, and a **Services** row: exchange simulator activity and reference price lookups,
    price service requests and provider budget, streaming subscriber overflow, API authentication
    failures and admin redrives.
- **OMS Services** (`oms-services`): per service, HTTP requests, errors and p95 latency (*no value*), JVM
  memory, CPU, threads, Kafka records consumed and lag, the DB connection pool and Kafka producer
  record errors.
- **OMS Pipeline** (`oms-pipeline`): what happens inside oms-core, in seven rows:
  - Intake: commands by type and outcome, HTTP command requests (rate; p95 *no value*), Kafka listener p95 (*no value*);
  - Pipelines: runs, p50/p95/p99 and failure ratio per pipeline;
  - Tasks: p95 per task, mean time per task (the bottleneck), the ten slowest tasks, task
    failures by error, and the pre-trade limit checks (rate; p95 *no value*);
  - Processors: errors of all five processors, p95 of create, lifecycle and fill (placement and corrections *no value*);
  - Publish: outbox publish rate and p95 by topic, Kafka template (p95 *no value*), outbox backlog, dead letters,
    held order trees, producer errors, outbox drains;
  - Database: Hikari pool, connection-acquire p95 and the ten slowest repository methods (both *no value*);
  - Traces: slow, failed and recent pipeline traces from Tempo.
- **OMS Infrastructure** (`oms-infrastructure`), from the Kafka and Postgres exporters:
  - Kafka: brokers, consumer-group lag by group and topic, group members, lag by partition,
    messages in per topic, partitions per topic;
  - Postgres, primary and replica side by side: up, connections, commits and rollbacks, deadlocks
    (5 min), database size, cache hit ratio;
  - Replication: slot lag (bytes) and slot active on the primary, heartbeat lag (oms-query) and
    replica heartbeat failures (oms-core).

Every `oms.*`, `simulator.*` and `kafka.dead.letters*` metric that the OMS services register is on at least one
dashboard: `DashboardMetricCoverageTest` reads these names from the sources of oms-core, oms-streaming-service, oms-exchange-simulator,
oms-price-service and oms-kafka-errors and fails, naming them, on any that no dashboard queries,
unless it is excluded there with a reason. `streaming_order_events_dropped` has another prefix and is on no
dashboard: query it in Explore.

A dashboard drafted through the Grafana MCP server is kept by exporting its JSON into that folder.

**The Grafana MCP server** (`grafana-mcp`, `localhost:8096/mcp`, registered in `.mcp.json`) lets an AI
assistant read dashboards and query Mimir, Loki and Tempo. It signs in as the local Grafana admin
(`GF_SECURITY_ADMIN_PASSWORD`), so it can also change dashboards.

**The MCP server's trace search is unreliable.** The `grafana` MCP tool `search_tempo_traces`
returned nothing on 2026-11-29 for queries that Tempo and Grafana's datasource proxy both answer.
Fetching a trace by id (`get_tempo_trace`) works. To search, call `grafana_api_request` on
`/api/datasources/proxy/uid/oms-tempo/api/search?q=<TraceQL>&start=<s>&end=<s>`.

## Alerts

Grafana alerts on the conditions that need an operator. The rules are in [Alert rules](#alert-rules), and what
to do is in the [runbooks](#runbooks). Everything is provisioned
read-only from `oms-core/grafana/provisioning/alerting/`, which compose mounts with the rest of
the provisioning folder:
- `oms-rules.yml`: rule group `oms` (evaluated every 30 s) in the folder **OMS**, next to the
  dashboards. Every rule reads Mimir (`oms-mimir`) in query `A`, which returns the measured value,
  and compares it in the threshold expression `C`, where the threshold is. In `oms-sla-latency` the limits are in `A`
  instead: it divides each p99 by its limit in milliseconds (`/ 1000`, `/ 250`), and `C` compares with 1. Change a
  threshold in the file and restart Grafana. A rule removed from `groups` must be listed under
  `deleteRules` by uid: Grafana does not delete a provisioned rule that merely disappears from the
  file. Editing a rule in the UI is refused.
- `oms-contact-points.yml`: the contact point `oms-webhook`, one webhook whose URL is the
  environment variable `OMS_ALERT_WEBHOOK_URL` of the `grafana` service. Compose defaults it to
  `http://alert-sink:8080/`, the `alert-sink` container (`mendhak/http-https-echo`, no published
  port), which answers 200 and logs every notification's JSON body: `docker logs alert-sink`.
  Point the variable at a real channel to deliver alerts to people; choosing one is an ops
  follow-up.
- `oms-policies.yml`: the notification policy. Provisioning **replaces org 1's whole policy
  tree**: the root and a route `grafana_folder = OMS` both go to `oms-webhook`, grouped by folder
  and alert name (wait 10 s, interval 1 min, repeat 4 h).

Each rule carries a `severity` label (`critical` or `warning`), a `summary`, a `description`, a
`runbook_url` to its section below (on GitHub `main`) and a link to the dashboard panel that shows
its signal.

### Alert rules

| Rule uid | Fires when | Pending | Severity | Panel (`oms-overview` unless named) |
|---|---|---|---|---|
| `oms-outbox-stuck` | `max(oms_outbox_stuck) > 0` | 1 min | critical | Outbox stuck |
| `oms-outbox-backlog-age` | `max(oms_outbox_oldest_age) > 60` s | 2 min | critical | Outbox oldest pending age and dwell p99 |
| `oms-dead-letters` | a service's `kafka_dead_letters` grew in the last 5 min (first-ever dead letter included), per `service_name` and `topic` | none | warning | Dead letters by service (5 min) |
| `oms-dead-letter-failures` | the same on `kafka_dead_letters_failed` | none | critical | Dead letters by service (5 min) |
| `oms-replication-lag` | `max(oms_query_replication_lag{service_name="oms-query"}) / 1000 > 30` s (`oms.query.max-replication-lag`) | 2 min | warning | Query replication lag |
| `oms-leadership` | the oms-core instances that reported in the last minute hold a role (`OUTBOX_RELAY`, `SCHEDULER`) other than exactly once, per `role` | 1 min | critical | Leadership held |
| `oms-core-metrics-absent` | no `oms_leadership_held` from oms-core in the last minute | 2 min | critical | Leadership held |
| `oms-sla-latency` | **provisional**: p99 `oms_order_time_to_ack` > 1 s or p99 `oms_order_oms_processing_time` > 250 ms over 5 min, with at least one order in the window, per `timer` | none | warning | Order SLA latency p99 |
| `oms-calendar-coverage` | `min by (venue) (oms_trading_calendar_coverage_days) < 30` | 5 min | warning | Trading calendar coverage (days) |
| `oms-unknown-venue` | `oms_trading_calendar_unknown_venue` grew in the last 15 min, per `venue` | none | warning | Unknown venues and pre-trade data refusals (15 min) |
| `oms-pretrade-config-refusals` | `oms_pretrade_limit_refusals{limit=~"no_limits\|no_reference_price"}` grew in the last 15 min, per `limit` | none | warning | Unknown venues and pre-trade data refusals (15 min) |
| `oms-kafka-consumer-lag` | **provisional**: an OMS consumer group has more than 1000 unread records on a topic, `kafka_consumergroup_lag` summed per `consumergroup` and `topic`; not the group of a stopped streaming service | 5 min | warning | `oms-infrastructure`: Consumer-group lag by group and topic |
| `oms-streaming-not-reading` | the groups `streaming-service-*` have no member at all, `kafka_consumergroup_members` summed, or there is no such group while the broker is up | 5 min | warning | `oms-infrastructure`: Consumer-group members |
| `oms-database-down` | the latest `pg_up` of the primary or the replica (within the last minute) is 0, per `service_name` | 1 min | critical | `oms-infrastructure`: Database up |
| `oms-commands-failed` | **provisional**: `oms_commands_consumed{outcome="failed"}` grew by more than 10 in the last 5 min, per `type` | none | warning | Commands consumed / s |
| `oms-commands-refused` | **provisional**: `oms_commands_consumed{outcome="refused"}` grew by more than 20 in the last 10 min, per `type` | none | warning | Commands consumed / s |
| `oms-command-log-write-failures` | `oms_command_log_write_failures` grew in the last 5 min | none | critical | Command log write failures |
| `oms-outbox-backlog-size` | **provisional**: `max(oms_outbox_pending) > 1000` rows | 5 min | warning | Outbox backlog |
| `oms-end-of-day-failures` | `oms_end_of_day_failures` grew in the last 15 min, per `step` and `venue` | none | critical | End of day (last 24 h) |
| `oms-database-pool-timeouts` | `hikaricp_connections_timeout` of oms-core grew in the last 5 min, per `pool` | none | critical | `oms-pipeline`: Connection pool |
| `oms-venue-fact-refused` | `kafka_dead_letters{exception="VenueFactRefusedException"}` of oms-core grew in the last 5 min, per `topic` | none | critical | `oms-pipeline`: Dead letters / s |
| `oms-event-log-inconsistent` | `max(oms_event_log_inconsistent) + max(oms_event_log_gaps) > 0` of oms-core | none | critical | Event log gaps and inconsistencies |

Every rule except `oms-core-metrics-absent` treats "no data" as Normal: a counter that has never
counted, or no order in the SLA window, is not an alert, and oms-core being gone is
`oms-core-metrics-absent`'s job. That rule turns absence into 0, so it never sees "no data". `oms-database-down`
needs the exporter to report `pg_up = 0`; with Alloy itself down there is no data and no alert, and
the cockpit shows every exporter-fed tile DOWN.

When Grafana cannot query Mimir, the rules go to the state Error (`execErrState`) and the notification is named
**DatasourceError** instead of the rule. It says nothing about the OMS: check Mimir (`docker compose ps mimir`).

### Limits of the alert rules

The rules that say a counter "grew" compare it with its value one window earlier. Two limits follow.
A restart sets the counter back to zero, so an event within one window after it can be missed. And
after a gap in the telemetry of more than 5 minutes (as far as Mimir looks back for a sample, whatever the
rule's window), or for a new instance, the counter's whole value counts as new, so old events can alert again. `oms-pretrade-config-refusals` is the exception: it
uses `increase()`, and its counters start at 0 with the service.

How the rules are checked: `AlertRulesProvisioningTest` (every queried metric is registered, every
rule reads Mimir and is routed to `oms-webhook`), `AlertRuleEvaluationTest` (each rule's
query, threshold and pending period fire and stay quiet on synthetic series pushed to a Mimir of the
compose version),
`AlertingProvisioningContainerTest` (Grafana at the compose version loads the files, follows them
across a restart, refuses UI edits), and `lgtm-smoke-test.ps1` on the running stack (below).

### Runbooks

Redrive, used by the outbox and dead-letter runbooks, is an operator action that needs a token with
the role `oms-ops`: the oms-ui **Outbox** and **Dead letters** views have a Redrive
button, and the API is described in [Command API, Redrive](../domain/interfaces/command-api.md).
Who redrove what, and how it ended, stays in the command log:
`select logged_at, principal, outcome, reason from command_log where source = 'REDRIVE' order by id desc`.

### oms-outbox-stuck

The relay parked an outbox row it could not publish; every later row of the same aggregate waits
behind it, so downstream consumers (streaming service, UI, venues) stop getting that order's events.
1. Find the parked row in the oms-ui **Outbox** view (or the read-only admin endpoint) and the
   relay's ERROR in Loki: `{service_name="oms-core"} |~ "(?i)outbox message"`.
2. Fix the cause: the message is too large, its schema is not registered, its record cannot be built, or the
   broker refuses it. A broker, schema registry or topic that is missing never parks a row; it shows as
   [`oms-outbox-backlog-age`](#oms-outbox-backlog-age).
3. Redrive the row. The rule resolves when `oms_outbox_stuck` is back to 0.

### oms-outbox-backlog-age

Pending rows are not leaving the outbox. Check, in order: a parked row holding its aggregate back
(`oms-outbox-stuck`); no `OUTBOX_RELAY` leader (`oms-leadership`); Kafka or the schema registry unreachable, or
the topic missing. The relay says so at WARN in one of two ways:
- `Outbox message … not published, will retry without counting an attempt: …` gives the error;
- `Outbox drain timed out after … ms awaiting the broker` is what you see first when Kafka goes away while oms-core
  runs: the producer keeps trying for longer than a drain waits, so no error is logged.

If none of these holds, the relay works but is slower than the load
([`oms-outbox-backlog-size`](#oms-outbox-backlog-size)). The age drops as soon as the relay publishes again.

### oms-dead-letters

A service wrote a record to the dead-letter topic of the source topic named in the alert:
it was not processed or not sent. Look at the record on `<topic>.<service>.DLT` in the oms-ui
**Dead letters** view, which shows the dead-letter topics of all services, and at the exception in the
service's logs. If the record is valid and the cause is fixed, the service and the topic decide how it is sent again:
- **oms-core, `commands`:** redrive it in that view. If it is not valid, tell its sender and release its hold
  ([below](#a-held-order-tree), step 3), or its order tree stays blocked.
- **oms-core, another topic:** the relay could not publish an event and parked its outbox row. Redrive the row
  in the **Outbox** view ([`oms-outbox-stuck`](#oms-outbox-stuck)), not the dead letter.
- **oms-exchange-simulator or oms-streaming-service:** there is no redrive. With `commands` as the topic, an answer
  of the simulated venue did not reach the OMS.

The alert resolves 5 minutes after the last dead letter. A dead letter within 5 minutes after a service
restart can be missed, because its counter starts again from zero. The dashboard panel misses it too: look
at the dead-letter topic itself.

#### A held order tree

A dead letter of oms-core from `commands` stops its order tree: every later command of the
tree is dead-lettered too (cause `KeyHeldException`, header `dlt-held-behind`) or answered `409` over REST,
until the tree's dead letters have been redriven. The panel **Held order trees** (`oms-pipeline`) counts
the trees that wait. Work through one tree at a time:
1. List its holds, oldest first. The first is the one that failed; the others wait behind it.
   ```sql
   select topic, record_partition, record_offset, record_key, cause, held_at, redriven_at
   from held_command_keys
   where root_order_id = '<root order id>' or record_key = '<order id>'
   order by held_at, record_offset;
   ```
   The position is that of the record in `commands`. Its dead letter has it in the headers
   `kafka_dlt-original-partition` and `kafka_dlt-original-offset`.
2. Fix the cause of the first one, then redrive the dead letters one by one from the top. Each row
   disappears when its command has been handled.
   - **`422` "Redrive the dead letter of … first"**: an earlier one of the tree is still there. Redrive that one.
   - **`422` "… was redriven and is not handled yet"**: wait until its row is gone. If it stays, for example
     because oms-core does not consume, redrive that earlier one again; a repeat is refused.
   - **It fails again**: its row is replaced by that of its new dead letter. After a fault that is the top
     of the list again: fix the fault and redrive the new dead letter. A refused fact of the venue goes to the
     end of the list: go on from the new top.
3. **To release a hold without redriving**, because the command is not to be applied, delete its row by its
   position. The command is then lost on purpose, and the next one of the tree may go:
   ```sql
   delete from held_command_keys where topic = 'commands' and record_partition = <p> and record_offset = <o>;
   ```
   Act before the dead-letter topic's retention ends: after it only this step is left.

#### A refused fact of the venue

Not every dead letter of `commands` is a fault. When
the record's cause is `VenueFactRefusedException` (`kafka.dead.letters{exception="VenueFactRefusedException"}`,
and one WARN line `<type> refused, kept for an operator on commands.oms-core.DLT: orderId=…`),
the venue reported a fill, accept, reject, cancel, cancel reject or replace that the order's state
did not allow, for example a fill after the OMS expired the order, or a fill that would overfill.
The OMS and the venue disagree about that order.
1. Read the reason in the record's exception message and the order's events.
2. If the cause can be removed, remove it and redrive the record. The refused fact holds its order (above).
   A fill that outran its accept has the accept waiting behind it: redrive the fill, which is
   refused again and lines up behind the accept; then redrive the accept, then the fill's new dead letter.
   A redriven fact is judged against the order as
   it is now, not as it was: before redriving a cancel reject or a replace, check that it still
   answers the request that is pending on the order.
3. If the order's state will not allow it (the order is expired or closed), the OMS cannot apply
   the fact. Book it outside the OMS, tell the venue's operator, and release its hold without redriving
   (above, step 3). The same holds for a fact
   refused on its `expectedOrderVersion` (`Expected version … but order … is at version …`): the
   redrive sends the original bytes, so the same version is refused again. Release its
   hold (above, step 3) and then have the sender send it again without the version, or book it. Sent before the
   release, the new one is held behind the old one. A fact refused for a string that is too long
   (`Validation failed: … size must be between …`) is refused on every redrive as well: treat it the same way.
   So is one that reuses an id (`commandId … was already applied to order … with other content: lastQty 50 -> 60`,
   or `execId …`, or `… was already used by another command on order …`). The first value is the OMS's, the second the
   venue's. Ask the venue's operator which is right. If the OMS is wrong, correct the fill with an `ExecutionCorrectCmd`; if it
   is a trade of its own, have the venue send it under a new id. Either way release the hold first.
4. Act within the dead-letter topic's retention (the broker default, seven days). After that the
   `REFUSED` command-log row remains, with the reason and the command as JSON.

The alert is per service and topic, not per record: while it fires, further refused facts raise no
new notification, and it resolves five minutes after the last one whether or not anyone acted. The
Dead letters view and `command_log` rows with outcome `REFUSED` and source `KAFKA` are the list to work from.
A second accept from oms-exchange-simulator after it replayed an order event is not such a dead
letter: it repeats the first one's `commandId` and is acknowledged as a duplicate.

### oms-dead-letter-failures

The dead-letter topic itself refused a record. Check the broker and that the `.DLT` topic exists and accepts
writes; the service logs the refused record. What became of it depends on the service in the alert:
- **oms-core** (outbox): the row is parked without a dead letter. It stays in the outbox and holds the later rows
  of its aggregate, so `oms-outbox-stuck` fires too. Redrive the row.
- **oms-exchange-simulator** (commands): the answer of the venue is lost, and the order stays as it is in the OMS.
  The ERROR line names the order.
- **oms-streaming-service:** nothing is lost while it runs. The record is read again until it is handled or
  dead-lettered, and the events behind it wait. The pause between two tries grows to 5 minutes, so the service can go
  on only some minutes after the repair. Do not restart it to speed that up: it starts at the end of the topics, so the
  record is skipped without a dead letter.

The rule does not see a failed dead letter of the consumers of `commands` (oms-core) and `oms_orders` (simulator).
Their record is read again too and blocks its partition, so `oms-kafka-consumer-lag` can fire. `oms-dead-letters`
counts each attempt, although the record is not on the dead-letter topic.

### oms-replication-lag

The read-only query service reads a replica more than 30 s behind the primary: its answers are
stale, and `http://localhost:8093/actuator/health/replica` is `DOWN`. The blotters and oms-ui read oms-core and are
not affected. Check
`postgres-replica` (replication running, disk, load) and the primary's WAL sender. A replica that
cannot be read reports a lag of NaN, which does not fire this rule; the `replica` health indicator
reports that case.

The rule also fires when the primary's oms-core is down, because no heartbeat is written then. The data is
not stale in that case: the health stays `UP` with the reason `primary-idle`. Start oms-core. If it runs, look in its log for:
- `[replica] not ready`: the replica could not be reached, migrated or subscribed when oms-core started (the line gives
  the error). oms-core writes no heartbeat until it is restarted and this succeeds;
- `[replica] heartbeat not written`: the write on the primary fails. Check the primary (`oms-database-down`).

With neither line, check `REPLICA_ENABLED`: it is off by default, also in a host-native run, and oms-core then writes no
heartbeat.

### oms-leadership

A role is held by no oms-core instance or by more than one. No `OUTBOX_RELAY` holder:
nothing reaches Kafka. No `SCHEDULER` holder: end of day does not run.
`/actuator/health/leadership` (no token needed) shows what an instance holds.

The alert's value does not tell the two cases apart: it is 1 for no holder and for two. This query in Explore lists the
instances that reported in the last minute, with 1 for a holder:
`last_over_time(oms_leadership_held{service_name="oms-core"}[1m])`. The panel "Leadership held" does not help: it shows
only the highest value of all instances, keeps that of a stopped one for five minutes or longer, and is red at the normal value 1.

Two holders mean that the instances use different databases: PostgreSQL gives the lock to one session per database, and
a restart changes nothing. If they share Kafka, they also share the consumer group, so each database gets only part of
the commands. Compare their `DB_URL` and stop the instance with the wrong one.

No holder has these causes:
- **The instance cannot reach the primary**: `Could not check … leadership; acting as a follower` in its log. See
  `oms-database-down`.
- **An instance whose metrics do not arrive holds the lock**, for example a host-native run on the same database with
  the export off. The role's work is done then. If no oms-core runs at the session's address, the session is left over
  from one that lost its network, and nobody does the work: end it with `select pg_terminate_backend(<pid>);`. A process
  on the host reaches the `postgres` container from the gateway address of the Docker network, not from its own. Find
  the session on the primary:

  ```sql
  -- objid 1330467585 is OUTBOX_RELAY, 1330467586 is SCHEDULER
  select l.objid, a.pid, a.client_addr, a.backend_start
  from pg_locks l join pg_stat_activity a on a.pid = l.pid
  where l.locktype = 'advisory' and l.granted and l.objid in (1330467585, 1330467586);
  ```
- **Kafka is switched off** (`KAFKA_ENABLED=false`): no relay runs, so nobody takes `OUTBOX_RELAY`.

A normal failover is not an alert: an instance that stops reporting leaves the window within a minute. Each oms-core
container reports its own series, because its id is the resource attribute `service.instance.id`, which Mimir turns into
the label `instance`. On a Linux host `HOSTNAME` is usually not exported, and every host-native instance is then
`oms-core`: two of them write to one series, and the rule can fire or stay quiet wrongly. Give each its own `OMS_INSTANCE_ID`.

### oms-core-metrics-absent

Mimir has received nothing from oms-core for 2 minutes: oms-core is down, or its telemetry path
(OTLP to Alloy to Mimir) is broken. Every other oms-core rule is blind meanwhile. Check
`docker compose ps oms-core`, its health endpoint, then Alloy (`http://localhost:12345`).

### oms-sla-latency

The p99 of `time_to_ack` or of `oms_processing_time` was above its **provisional** limit (1 s and
250 ms) over the last 5 minutes; the alert's value is p99 divided by the limit, its `timer` label
says which. `time_to_ack` ends at the create's commit; `oms_processing_time` ends when the broker
acknowledges the order's creation, so it includes the time in the outbox. If only
`oms_processing_time` is high, compare it with the outbox dwell p99 on the OMS Overview panel
"Outbox oldest pending age and dwell p99": a high dwell means the relay or the broker is behind
(the outbox alerts and the relay's log), not the creates. Otherwise look at the OMS Pipeline
dashboard for the slow pipeline or task, and at the slow traces. If no pipeline is slow, the time went before or after it:
- before: a `MARKET` or `MARKET_ON_CLOSE` create first waits for the price service (up to about 4 s; its call is a span
  in the trace), and every create waits for a database connection (pending connections on the panel "Connection pool");
- after: the command-log row and the commit, which have no span. They are slow when the primary's disk is.

The limits are placeholders until NFR-006 has agreed targets; change them in `oms-rules.yml`.

### oms-calendar-coverage

A venue's trading calendar has holiday data for fewer than 30 more days
(`holidays-covered-until`). After that date, expiry and end of day treat every weekday as
a trading day. Add the next year's holidays to the venue in `trading-calendar.yml` (or the
`oms.trading-calendar.*` properties) and move `holidays-covered-until`.

### oms-unknown-venue

Orders named a venue without a trading calendar and used the default venue's calendar, so their
expiry and end-of-day close follow the wrong session. The WARN in oms-core's log names each order.
Configure the venue or correct the sending client. `venue="OTHER"` means a value that
does not look like a MIC.

### oms-pretrade-config-refusals

Pre-trade limits refused orders because reference data is missing, not because a limit
was exceeded: `no_limits` means the account has no limits row, `no_reference_price` means the
instrument has no reference price. Add the account's limits or the instrument's price. Refusals by
quantity, notional, exposure or currency are the limits working and do not alert.

`no_reference_price` also counts `MARKET` and `MARKET_ON_CLOSE` orders refused because the price service is unavailable.
If oms-core logged `Price service circuit opened after n consecutive failures` and the OMS Overview
panel shows "price service circuit open" at 1, oms-core is not calling the price
service: every create of these two types is refused at once for the open period
(`OMS_PRICE_SERVICE_CIRCUIT_OPEN_FOR`, 30 s), then one create tries again. Check oms-price-service
(`docker compose ps`, its log, `OMS_PRICE_SERVICE_URL`). The circuit closes by itself on the first
successful trial (`Price service circuit closed` in the log); nothing needs a restart. Priced orders
are not affected.

### oms-kafka-consumer-lag

An OMS consumer group (`orders-group` of oms-core, `exchange-simulator`, `streaming-service-<random>`)
has had more than 1000 unread records on a topic for 5 minutes, measured on the broker, so it
fires even when the consumer is down. The threshold is **provisional**. Look at the
OMS Infrastructure dashboard: `Consumer-group members` at 0 means nobody is reading (the service is
down: `docker compose ps`, its logs); members present and lag growing means the consumer is too slow
or stuck (see its log and, for oms-core, the pipeline panels). The lag drains by itself
once the consumer is back; nothing is lost while it waits.

Each start of oms-streaming-service has a group of its own. A stopped one leaves its group behind for 7 days,
with a lag that keeps growing, so the alert and the panels leave out streaming groups without a member. When none has
a member, no `streaming-service-` line is on the panel and [`oms-streaming-not-reading`](#oms-streaming-not-reading) fires instead.

### oms-streaming-not-reading

No instance of oms-streaming-service has read the order and fill topics for 5 minutes: all are down or cannot
reach Kafka. No blotter gets live updates; orders are processed as usual. Check `docker compose ps` and the service's log, which
names its group at the start ("Reading ... in the consumer group ..."). `/actuator/health/readiness` on port 8092 answers 503
until the instance has started to read both topics. It does not go back to 503 when the instance loses Kafka later, so a 200 does
not prove that it reads. The blotters connect again by themselves and take a new snapshot. The alert also fires
when there is no streaming group at all, because the broker soon removes an empty one that has no offsets.

It looks at all instances together. One that loses Kafka while others read raises no alert. The panel shows it: each
instance that reads has a line of its own, and the line of this one is gone. Its log does not say
plainly that it stopped reading: look for warnings of the Kafka client, such as `Connection to node ... could not be established`.
When Kafka does not answer at all instead of refusing the connection, there may be no such warning.
`Error consuming` means that reading ended with an error and is started again, which can also come after Kafka is back.

### oms-database-down

Alloy's Postgres exporter could not reach `postgres` or `postgres-replica` for a minute
(`pg_up = 0`). The primary down stops every command and the outbox. The replica down stops the
query service and archive replication: the primary keeps the slot's WAL until
`max_slot_wal_keep_size` (2 GB), then invalidates the slot, and the replica must be subscribed again. Do not empty it for that: it holds the
only copy of archived orders. Follow
[Operating the archive replica](../architecture/concepts/retention-and-archive.md#operating-the-archive-replica).
Check `docker compose ps`, the database's logs (`docker logs postgres-replica`) and its disk; start
it again. The replication slot lag on OMS Infrastructure shows how much WAL is waiting.

### oms-commands-failed

More than 10 attempts to process one command type failed within 5 minutes; the threshold is
**provisional**. Only commands from Kafka are counted, and the counter counts attempts: a retried
record counts once per attempt. One command that fails for good is retried about ten times and then
dead-lettered, which stays below the threshold (`oms-dead-letters` covers it). So either many
commands fail, or one is retried without end: it keeps meeting a concurrency failure, or its dead letter
or its hold cannot be written because Kafka or the database is away.
1. List the failures with their reasons. Do not search by order: a create that failed has no order id.

   ```sql
   select received_at, type, order_id, command_id, reason
   from command_log
   where outcome = 'FAILED' and source = 'KAFKA' and received_at > now() - interval '15 minutes'
   order by received_at desc;
   ```

2. A reason with "lock timeout", or "Connection is not available" in the log (which leaves no
   command-log row), leads to
   [Database waits](#database-waits-lock-statement-and-pool-timeouts).
3. The type `undecodable` is a record that could not be read as a command. It has no command-log
   row. The record can be a valid command: when the schema registry is away and oms-core has not read the schema
   before, for example after a restart, the command is retried for two minutes (`KAFKA_RETRY_FOR`) and each attempt
   is counted. If the registry is back by then, nothing is lost. After that the command is on the dead-letter topic,
   and its exception message names the schema registry or the schema id: bring the registry back, then redrive.
   Any other record of this type was dead-lettered at once: look at it on the dead-letter topic.
   A type that oms-core does not process, such as `QuoteCreateCmd`, has no command-log row either.
4. Redrive the dead-lettered records once the cause is gone.

The alert resolves when the failures leave the 5-minute window, although the cause may remain.

### oms-commands-refused

More than 20 commands of one type from Kafka were refused within 10 minutes; the threshold is
**provisional**, and refusals over REST are not counted. A refusal is a rule working, and a few are
normal: redelivered or repeated commands are refused too. Many mean that a producer sends commands
the orders' state does not allow, or sends them twice.
1. Read the reasons with the query of `oms-commands-failed`, with outcome `REFUSED`.
2. Correct the producer. A refused fact of the venue is also a dead letter: see
   `oms-venue-fact-refused`.

The alert resolves when the refusals leave the 10-minute window, although the cause may remain.

### oms-command-log-write-failures

The audit row of a refused, forbidden or failed command, or of a redrive, could not be written, so `command_log` has a gap. The
command itself was answered as usual. oms-core's ERROR line `Could not log <outcome> <type> for
order <orderId> (commandId <id>)` names the command and says why the write failed. It does **not**
say why the command was refused or failed: the command's outcome line, just after it and with the
same `commandId`, does. Neither names the sender. Two kinds have another line instead, just before the ERROR line, that names the
principal: `Command refused for missing role` for a `FORBIDDEN` command, and `[redrive]` for a redrive (`OutboxRedrive`,
`CommandRedrive`). Keep the lines with the audit record. Then check the database (`oms-database-down`,
`oms-database-pool-timeouts`). The alert resolves 5 minutes after the last failure, although the
gap and its cause may remain.

### oms-outbox-backlog-size

More than 1000 rows have been waiting in the outbox for 5 minutes; the threshold is **provisional**.
The blotter, the venue and every other consumer see the events late. Check, in order: a parked row
(`oms-outbox-stuck`), the age of the oldest row (`oms-outbox-backlog-age`), the relay's leader
(`oms-leadership`), the broker, and the publish time and outbox dwell on the dashboards. If the age
stays low while the count is high, the relay is working and commands arrive faster than it
publishes: the backlog drains once the load falls.

### oms-end-of-day-failures

The end-of-day step in the alert could not process orders of the venue. `expire`: due orders are
still open, and the expiry poll retries them on its next run. `close`: finished orders are not yet
`CLOSED`, and wait for the next end of day. The log names each order: `OrderExpireCmd` or
`OrderCloseCmd`, followed by `failed` (ERROR, with the exception) or `lost to a concurrent command`
(WARN). To list what is left:

```sql
-- step expire: open orders that are due
select order_id, state, time_in_force, expire_time
from orders
where state in ('LIVE', 'UNACK')
  and (expire_time <= now() or expire_time is null or time_in_force = 'GOOD_TILL_CANCEL')
order by expire_time;

-- step close: set the cutoff to the time in the log line "End of day of <venue> at <cutoff>: …"
with cutoff as (select timestamptz '2026-12-24 19:00:00+00' as at)
select o.order_id, o.state
from orders o, cutoff
where (o.state in ('FILLED', 'CXL', 'REJ', 'EXP')
       and not exists (select 1 from order_events e
                       where e.order_id = o.order_id and e.time_stamp >= cutoff.at))
   or (o.state = 'EXP' and o.expire_time <= cutoff.at);
```

Both queries cover every venue, while the alert names one. An open order without an `expire_time` and a
`GOOD_TILL_CANCEL` order are always due. Fix the cause before the next run; "lock timeout" leads to
[Database waits](#database-waits-lock-statement-and-pool-timeouts). The alert resolves 15 minutes
after the last failure, although the orders may still be unprocessed.

The metric counts orders, so a run that ends before its first order does not raise this alert:
- a run that fails, for example because it gets no connection from the pool, is in the log at ERROR: `Expiry poll failed`
  or `End of day of venue <venue> failed`;
- a run is skipped when the primary cannot be reached. The log then has only the WARN
  `Could not check SCHEDULER leadership`.

The next poll expires the orders that are due; finished orders wait for the next end of day.

### oms-database-pool-timeouts

A caller gave up waiting for a database connection: commands fail and REST answers `500`. Either the primary
cannot be reached (`oms-database-down`), or the pool is exhausted, usually by a held lock or a slow statement. Follow "Pool timeouts" in
[Database waits](#database-waits-lock-statement-and-pool-timeouts). The alert resolves 5 minutes
after the last timeout, although the cause may remain. The linked panel shows the pool's
connections, not the timeouts.

### oms-venue-fact-refused

The venue reported a fill, accept or other fact that the order's state does not allow, so it was
kept on the dead-letter topic of the topic in the alert. The OMS and the venue disagree about an
order until someone acts. `oms-dead-letters` fires for the same record; this alert names the cause.
1. List **all** refused facts: the `command_log` rows with outcome `REFUSED` and source `KAFKA`, with the query of
   `oms-commands-failed`, its interval widened to the time the alert began. Only the venue's
   commands (accepts, rejects, fills and the like) that are not repeats are refused facts. A reason that
   starts with `Held behind` marks a command that waits behind a dead letter, not a refused fact. The alert carries the topic, not the order, and further facts raise no
   new notification while it fires. The oms-ui **Dead letters** view has the records themselves,
   but only the latest 50, and shows the cause `VenueFactRefusedException` in a record's detail.
2. Decide for each one, as described under "A refused fact of the venue" in
   [oms-dead-letters](#oms-dead-letters): remove the cause and redrive it, or book it outside the
   OMS, tell the venue's operator and release its hold. Until then the order takes no command.

The alert resolves 5 minutes after the last refused fact, whether or not anyone acted.

### oms-event-log-inconsistent

The event-log reconciler found orders that do not agree with their events: the `orders` row is not what
the latest event says, or a version is missing. Something changed an order or its log past the command
path, or a bug did. The audit trail of these orders cannot be trusted until it is explained.

1. **Find the orders.** The alert does not name them; the oms-core log does, at WARN:
   `{service_name="oms-core"} |~ "Event log (inconsistent|gap)"`. A line is one of
   - `… order <id>: orderVersion=… highestVersion=… keys=…`, from the check of every changed order. `orderVersion=null`: no
     `orders` row has this id;
   - `… the row differs from its latest event in {…}`, `… the order has no events`, `running notional …` or
     `missing versions [...]`, from the sample.

   At most `oms.reconciliation.coverage.max-logged` lines of the first kind are written per run. The line
   `Event-log reconciliation: … more findings not logged` says how many were left out; the query above does not
   match it. An order that has both faults has two lines and counts twice in the alert's value.
2. **Look at each order**: its row, its history (`GET /api/query/orders/{orderId}/events`), its rows in the
   [command log](../domain/model/command-log.md), and who had access to the database at the time.
3. **Repair by hand.** The OMS repairs nothing. Commands for an order whose row is behind its events fail on the
   version they try to append. Over Kafka such a command is retried without end, and the later commands of its
   partition wait behind it until the row is repaired.

**The alert can resolve although nothing was repaired**: work from the log lines, not from the alert's state.
- The check of the changed orders reports a finding in one run, or in two when it falls in the overlap. The next
  run checks only what changed since.
- The sample reports a finding again in every run, as long as the order is among the 50 with the newest events
  (`oms.reconciliation.recent`). On a quiet system the alert stays for that long.
- A run that fails (`Event-log reconciliation failed` at ERROR) never lowers the value. The alert then stays until a
  run completes.

The check of the changed orders does not notice an order whose only recent event was deleted, unless the sample meets it. After a restart or a change of leader the last hour is checked again and the orders are reported
once more.

| Setting | Default | Meaning |
|---|---|---|
| `oms.reconciliation.coverage.lookback` | `1h` | How far the first run looks back. Raise it for one start after a longer outage |
| `oms.reconciliation.coverage.overlap` | `2m` | How much of the last run is read again; keep it above the longest an open transaction may last |
| `oms.reconciliation.coverage.window` | `10m` | The most one statement covers |
| `oms.reconciliation.coverage.max-logged` | `20` | WARN lines per run |

### Database waits: lock, statement and pool timeouts

`oms-database-pool-timeouts` alerts on pool timeouts, and `oms-commands-failed` on attempts that keep
failing, lock timeouts included; this is what an operator sees and does. The limits themselves are
in [Transaction Handling](../architecture/patterns/transaction-handling.md#bounded-waits).
oms-core logs them once at start-up: "Database waits are bounded: lock … ms,
statement … ms, idle in transaction … ms, connection … ms".

#### Lock timeouts

A command waited longer than the lock limit (3 s) for a row another session
holds. It is retried and applied once the holder is done, so a few are normal under load; many on
one order mean something holds its row.

- What shows it:
  - `command_log` rows with outcome `FAILED` and a reason containing "lock timeout", one per
    attempt;
  - `oms_commands_consumed{outcome="failed"}` rising while `applied` stalls for that type;
  - one WARN line `<type> lost to a concurrent command: orderId=… cause=…` per attempt (Loki:
    `{service_name="oms-core"} |= "lock timeout"`), and over Kafka an ERROR from the 120th attempt;
  - over REST the caller gets `409` with `retryable: true`.
- Find the holder on the primary, oldest open transaction first:

  ```sql
  select pid, application_name, state, now() - xact_start as open_for, left(query, 80) as last_query
  from pg_stat_activity
  where xact_start is not null and pid <> pg_backend_pid()
  order by xact_start
  limit 10;
  ```

  - A session of oms-core that sits `idle in transaction` is ended by PostgreSQL after the idle
    limit (60 s), which releases its locks; nothing to do.
  - A session from outside the pool (`psql`, a tool) has no limit. Ask its owner to commit, or end
    it: `select pg_terminate_backend(<pid>);`.

#### Pool timeouts

A caller got no connection within the connection timeout (5 s):
"Connection is not available, request timed out" in the log, `500` over REST. Kafka commands are
retried for the window and then dead-lettered (redrive them when the pool is back). The dead letter needs a
connection too, for its hold: without one the command is read again until the pool is back, and nothing is
on the dead-letter topic. There is no `command_log` row for such an attempt.

- `hikaricp_connections_active` at the pool size (32) with `hikaricp_connections_pending` above
  0 means the pool is exhausted; `hikaricp_connections_timeout` counts the callers that gave up. Callers
  that give up while few connections are active mean that the database cannot be reached: check it first.
- The usual cause is statements that are slow or wait: look at lock timeouts above and at the
  database panels on OMS Infrastructure. More instances or a larger pool only help when the
  database has room.

#### Cancelled statements

"canceling statement due to statement timeout" in oms-core's and
PostgreSQL's log: one statement ran longer than the statement limit (30 s). Kafka retries the
command for the window; a statement that is always that slow ends on the dead-letter topic and
needs a fix, not a higher limit.

#### Changing or lifting a wait limit

Set `DB_LOCK_TIMEOUT_MS`, `DB_STATEMENT_TIMEOUT_MS`,
`DB_IDLE_IN_TRANSACTION_TIMEOUT_MS` or `DB_CONNECTION_TIMEOUT_MS` and restart; 0 switches a
limit off and is logged as a WARN at start-up (for the connection timeout: callers then wait for a
connection without end). oms-core refuses to start, naming the
settings, when the idle limit is not above `OUTBOX_DRAIN_TIMEOUT_MS`, when the lock limit is not
below the statement limit, or when `DB_URL` (or `spring.liquibase.url`, when one is set) carries
an `options` parameter.

## Checking the telemetry

`pwsh -File oms-core/scripts/lgtm-smoke-test.ps1` sends traffic and checks that traces, logs and
metrics arrive (exit 0 when every check passes). It also checks:
- that pipeline spans sit below the HTTP and Kafka entry spans;
- that a correlation id finds the command and its publishes;
- the pipeline and task series in Mimir, and the `oms-pipeline` dashboard;
- the provisioned alert rules match `oms-rules.yml`, every rule's
  query runs and every rule is Normal (waiting up to 6 minutes), then one undecodable record on
  `commands` makes `oms-dead-letters` fire for oms-core and `alert-sink` log the notification.

It also runs `oms-core/scripts/dashboard-panel-check.ps1`, but only on Windows, because it starts it with
`powershell`. On Linux run that script yourself with `pwsh -File`, also when the line `S82-AC-7` says PASS: the
smoke test then reads the exit code of an earlier command. The script runs every panel query of
every provisioned dashboard (collapsed rows included) over the last 15 minutes and fails on an error, or on an empty panel
that is not on its list of rare-event panels. Run it right after the smoke test: without recent orders, panels are empty.

`pwsh -File oms-core/scripts/infrastructure-monitoring-check.ps1`
checks the cockpit and the infrastructure panels on the running stack: every health tile reads 1;
it stops `exchange-simulator` (its tile reads 0 within 2 minutes, its consumer group lags on the
broker once orders are sent) and `postgres-replica` (its tile reads 0, the slot lag grows,
`oms-database-down` fires and reaches `alert-sink`), and starts both again, also on failure. Run it in
a quiet window.

`pwsh -File oms-core/scripts/instrumentation-overhead.ps1 -Out <file.json>` sends 500 orders one after the other and writes
the p99 of `oms_order_oms_processing_time` and the HTTP latency to the file. With `-Baseline <file.json>`, the file of an
earlier run, it exits 1 when the p99 is higher by more than 10 % and by more than 2 ms. See also
[NFR-007 Observability](../capabilities/non-functional-requirements/NFR-007-observability.md).
