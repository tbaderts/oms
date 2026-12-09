---
type: Architecture
title: "Observability"
description: "The Grafana LGTM stack of the OMS: services push traces, logs and metrics over OTLP to Grafana Alloy, which feeds Tempo, Loki and Mimir; Grafana shows the provisioned OMS dashboards, links traces to logs and metrics, and alerts through the provisioned OMS alert rules."
tags: [infrastructure, observability, telemetry, grafana, opentelemetry, logs, traces, metrics, alerting]
status: draft
updated: "2026-12-09T12:00:00Z"
generated: { by: claude-code/claude-opus-5-5, at: "2026-11-14T12:00:00Z" }
sources:
  - resource: "repo:docker-compose.yml"
  - resource: "repo:oms-core/alloy-config.alloy"
  - resource: "repo:oms-core/grafana/dashboards/oms-overview.json"
  - resource: "repo:oms-core/grafana/dashboards/oms-services.json"
  - resource: "repo:oms-core/grafana/dashboards/oms-pipeline.json"
  - resource: "repo:oms-core/grafana/provisioning/alerting/oms-rules.yml"
  - resource: "repo:oms-core/grafana/provisioning/alerting/oms-contact-points.yml"
  - resource: "repo:oms-core/grafana/provisioning/alerting/oms-policies.yml"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/AlertRulesProvisioningTest.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/AlertRuleEvaluationTest.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/AlertingProvisioningContainerTest.java"
  - resource: "repo:oms-core/scripts/dashboard-panel-check.ps1"
  - resource: "repo:oms-core/scripts/instrumentation-overhead.ps1"
  - resource: "repo:oms-core/scripts/lgtm-smoke-test.ps1"
  - resource: "repo:oms-core/src/main/resources/application.yml"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/limits/PreTradeLimitService.java"
---
# Observability

```mermaid
flowchart LR
  core[oms-core] & stream[streaming-service] & sim[exchange-simulator] -->|OTLP/HTTP 4318| alloy[Grafana Alloy]
  infra[infrastructure containers] -->|stdout via docker.sock| alloy
  alloy --> tempo[(Tempo: traces)]
  alloy --> loki[(Loki: logs)]
  alloy --> mimir[(Mimir: metrics)]
  tempo & loki & mimir --> grafana[Grafana :3000]
  agents([AI assistants]) -->|MCP| gmcp[grafana-mcp :8096] --> grafana
```

The four Java services **push** all three signals over OTLP/HTTP to Alloy when
`OTLP_EXPORT_ENABLED=true` (compose sets it). Alloy is the only agent: it forwards to Tempo, Loki and
Mimir and also ships the stdout of the infrastructure containers to Loki (the services' own logs
arrive over OTLP, not stdout). Nothing scrapes `/actuator/prometheus` any more. On oms-core and the
query service it, `/actuator/metrics` and `/actuator/projections` need a token with the role `oms-ops`
(SPEC-0098; `401` without a token, `403` without the role); `/actuator/health` and `/actuator/info`
stay open. The load suite reads `/actuator/prometheus` with an ops token: `OMS_LOAD_OPS_TOKEN` when
set, else client credentials of `OMS_LOAD_OPS_CLIENT_ID` / `OMS_LOAD_OPS_CLIENT_SECRET` (defaults
`oms-ops-dev` / `dev-ops-secret`), which it also uses for its `OrderCloseCmd` retention pass. The
developer cockpit's `scrape` tiles read oms-core's `/actuator/prometheus` without a token and so
answer `401` until the cockpit can send one (a follow-up of SPEC-0098). Every series, stream
and trace is labelled `service_name` (`oms-core`, `oms-exchange-simulator`, …); Mimir series also
carry `job="oms/<service>"`, and oms-core's also `instance` (its resource attribute
`service.instance.id`: `OMS_INSTANCE_ID`, else the host name, which is the container id in compose;
SPEC-0100). How a service produces its telemetry:
[Logging and Tracing](../architecture/patterns/logging-and-tracing.md).

## Logs

Loki (3100). Each line carries the trace and span ids and the MDC (`commandId`, `correlationId`),
so Grafana jumps from a log line to its trace. Query by `service_name`.

## Traces

Tempo (3200, API only; OTLP arrives from Alloy inside the network). Sampling is 1.0 in compose and
0.1 by default elsewhere (`TRACING_SAMPLING_PROBABILITY`). HTTP and Kafka hops continue a trace; the
transactional outbox starts a new one, so a business flow is followed by `correlationId`.

Inside oms-core, every command's entry span (HTTP server or Kafka consumer) holds:
- a processor span;
- a `pipeline <name>` span, with `oms.order_id`, `oms.correlation_id` and `oms.command_type`;
- one `task <name>` span per task.

Under `task ValidateOrderTask`, the pre-trade limit check adds two spans (SPEC-0116):
- `limits account-lock`: the `SELECT … FOR UPDATE` on the account's `account_limit` row and its
  refresh, so it includes the wait for the row lock while another create of the same account holds it;
- `limits open-exposure`: the account's open-exposure sum.

Failures are ERROR spans. The relay's `outbox publish <topic>` span carries the same ids. Find a
whole flow with `{ span.oms.correlation_id = "<id>" }`, and a slow task with `{ span.oms.pipeline
!= nil && duration > 100ms }`. Details:
[Logging and Tracing](../architecture/patterns/logging-and-tracing.md) (SPEC-0082).

## Metrics

Mimir (9009, Prometheus API under `/prometheus`). oms-core's order-flow metrics include
`oms_order_events{event}`, `oms_orders_by_state{state}`, `oms_executions_quantity_*{side}`, the SLA
histograms `oms_order_time_to_ack`, `oms_order_oms_processing_time`, `oms_order_market_round_trip`,
and outbox pending, stuck and oldest-age gauges ([Order SLA Monitoring](../capabilities/order-sla-monitoring.md)).

Processing metrics (SPEC-0082), all with histogram buckets:
- `oms_pipeline_*{oms_pipeline, outcome, oms_command_type, error}`: one per pipeline run;
- `oms_task_*{oms_pipeline, oms_task, outcome, error}`: one per task;
- `oms_outbox_publish_*{topic, oms_aggregate_type, error}`: one per outbox row sent;
- the processor timers `oms_order_create_processor_process_*`, `oms_execution_processor_process_*`
  and `oms_order_lifecycle_processor_process_*`.

The two limit-check spans also record timers, the observations `oms.limits.account-lock` and
`oms.limits.open-exposure` (series `oms_limits_account_lock_*` and `oms_limits_open_exposure_*`),
with `error` set when the step throws and no account tag (SPEC-0116).

End of day and trading calendars (SPEC-0104):
- `oms_end_of_day_orders{step, venue}` and `oms_end_of_day_failures{step, venue}`: expiries and
  closes by step (`expire`, `close`) and venue (MIC); present at 0 from startup for every configured
  venue. Dashboards that sum by `step` are unchanged;
- `oms_trading_calendar_unknown_venue{venue}`: orders naming a venue without a calendar, which
  fell back to the default venue (`venue` is the MIC, or `OTHER` when the value does not look like one);
- `oms_trading_calendar_coverage_days{venue}`: days of holiday data left in a venue's calendar, for
  venues with `holidays-covered-until`; the alert `oms-calendar-coverage` fires below 30 days.

Operator redrives (SPEC-0099):
- `oms_admin_redrive_total{kind, outcome}`: one per redrive call that reaches the service; `kind` is
  `OUTBOX` or `COMMAND`, `outcome` one of `REDRIVEN`, `NOT_FOUND`, `NOT_PARKED`, `NOT_REDRIVABLE`,
  `UNAVAILABLE`, `ERROR`;
- each call also writes one `[redrive]` log line (INFO when redriven, WARN otherwise) with
  `kind`, `target` (`outbox/<id>` or `<dlt topic>/<partition>/<offset>`), `outcome` and
  `principal`, also as the attributes `redrive.kind`, `redrive.target`, `redrive.outcome` and
  `principal`. Find who redrove what in Loki with `{service_name="oms-core"} |= "[redrive]"`.

Timer values are in **milliseconds**, the OTLP registry's base unit, and so are their `le`
bounds. No metric carries an order, correlation or other id as a label.

## Dashboards

Provisioned read-only from `oms-core/grafana/dashboards/*.json` into the OMS folder:
- **OMS Overview** (`oms-overview`):
  - order events per second, orders by state, fills and filled quantity by side;
  - commands consumed, SLA latency p99, outbox health, end of day, warnings and errors;
  - health panels (SPEC-0082): leadership held, event-log gaps and inconsistencies, command-log
    write failures and retention;
  - for the alert rules (SPEC-0100): query replication lag, dead letters by service (5 min),
    trading calendar coverage, and unknown venues and pre-trade data refusals (15 min).
- **OMS Services** (`oms-services`): per service, HTTP requests, errors and p95 latency, JVM
  memory, CPU, threads, Kafka records consumed and lag. Since SPEC-0082 also the DB connection
  pool and Kafka producer record errors.
- **OMS Pipeline** (`oms-pipeline`, SPEC-0082): what happens inside oms-core, in seven rows:
  - Intake: commands by type and outcome, HTTP command requests, Kafka listener p95;
  - Pipelines: runs, p50/p95/p99 and failure ratio per pipeline;
  - Tasks: p95 per task, mean time per task (the bottleneck), the ten slowest tasks, task
    failures by error;
  - Processors: p95 and errors;
  - Publish: outbox publish rate and p95 by topic, Kafka template, outbox backlog, dead letters,
    producer errors;
  - Database: Hikari pool, connection-acquire p95, the ten slowest repository methods;
  - Traces: slow, failed and recent pipeline traces from Tempo.

A dashboard drafted through the Grafana MCP server is kept by exporting its JSON into that folder.

**The MCP server's trace search is unreliable.** The `grafana` MCP tool `search_tempo_traces`
returned nothing on 2026-11-29 for queries that Tempo and Grafana's datasource proxy both answer.
Fetching a trace by id (`get_tempo_trace`) works. To search, call `grafana_api_request` on
`/api/datasources/proxy/uid/oms-tempo/api/search?q=<TraceQL>&start=<s>&end=<s>`.

## Alerts

Grafana alerts on the conditions that need an operator (SPEC-0100). Everything is provisioned
read-only from `oms-core/grafana/provisioning/alerting/`, which compose mounts with the rest of
the provisioning folder:
- `oms-rules.yml`: rule group `oms` (evaluated every 30 s) in the folder **OMS**, next to the
  dashboards. Every rule reads Mimir (`oms-mimir`) in query `A`, which returns the measured value,
  and compares it in the threshold expression `C`, the only place a threshold lives. Change a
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

| Rule uid | Fires when | Pending | Severity | Panel (`oms-overview`) |
|---|---|---|---|---|
| `oms-outbox-stuck` | `max(oms_outbox_stuck) > 0` | 1 min | critical | Outbox stuck |
| `oms-outbox-backlog-age` | `max(oms_outbox_oldest_age) > 60` s | 2 min | critical | Outbox oldest pending age |
| `oms-dead-letters` | a service's `kafka_dead_letters` grew in the last 5 min (first-ever dead letter included), per `service_name` and `topic` | none | warning | Dead letters by service (5 min) |
| `oms-dead-letter-failures` | the same on `kafka_dead_letters_failed` | none | critical | Dead letters by service (5 min) |
| `oms-replication-lag` | `max(oms_query_replication_lag{service_name="oms-query"}) / 1000 > 30` s (`oms.query.max-replication-lag`) | 2 min | warning | Query replication lag |
| `oms-leadership` | the oms-core instances that reported in the last minute hold a role (`OUTBOX_RELAY`, `SCHEDULER`) other than exactly once, per `role` | 1 min | critical | Leadership held |
| `oms-core-metrics-absent` | no `oms_leadership_held` from oms-core in the last minute | 2 min | critical | Leadership held |
| `oms-sla-latency` | **provisional**: p99 `oms_order_time_to_ack` > 1 s or p99 `oms_order_oms_processing_time` > 250 ms over 5 min, with at least one order in the window, per `timer` | none | warning | Order SLA latency p99 |
| `oms-calendar-coverage` | `min by (venue) (oms_trading_calendar_coverage_days) < 30` | 5 min | warning | Trading calendar coverage (days) |
| `oms-unknown-venue` | `oms_trading_calendar_unknown_venue` grew in the last 15 min, per `venue` | none | warning | Unknown venues and pre-trade data refusals (15 min) |
| `oms-pretrade-config-refusals` | `oms_pretrade_limit_refusals{limit=~"no_limits\|no_reference_price"}` grew in the last 15 min, per `limit` | none | warning | Unknown venues and pre-trade data refusals (15 min) |

Every rule except `oms-core-metrics-absent` treats "no data" as Normal: a counter that has never
counted, or no order in the SLA window, is not an alert, and oms-core being gone is
`oms-core-metrics-absent`'s job. That rule turns absence into 0, so it never sees "no data".

How the rules are checked: `AlertRulesProvisioningTest` (every queried metric is registered, every
rule reads Mimir and is routed to `oms-webhook`), `AlertRuleEvaluationTest` (each rule, converted to
a Prometheus rule, fires and stays quiet on synthetic series in `promtool test rules`),
`AlertingProvisioningContainerTest` (Grafana at the compose version loads the files, follows them
across a restart, refuses UI edits), and `lgtm-smoke-test.ps1` on the running stack (below).

### Runbooks

Redrive, used by the outbox and dead-letter runbooks, is an operator action that needs a token with
the role `oms-ops` (SPEC-0098): the oms-ui **Outbox** and **Dead letters** views have a Redrive
button, and the API is described in [Command API, Redrive](../domain/interfaces/command-api.md)
(SPEC-0099).

### oms-outbox-stuck

The relay parked an outbox row it could not publish; every later row of the same aggregate waits
behind it, so downstream consumers (streaming service, UI, venues) stop getting that order's events.
1. Find the parked row in the oms-ui **Outbox** view (or the read-only admin endpoint) and the
   relay's ERROR in Loki: `{service_name="oms-core"} |= "outbox"`.
2. Fix the cause (topic missing, message too large, broker refusing).
3. Redrive the row. The rule resolves when `oms_outbox_stuck` is back to 0.

### oms-outbox-backlog-age

Pending rows are not leaving the outbox. Check, in order: a parked row holding its aggregate back
(`oms-outbox-stuck`); no `OUTBOX_RELAY` leader (`oms-leadership`); Kafka unreachable (oms-core
producer errors on the OMS Pipeline dashboard). The age drops as soon as the relay publishes again.

### oms-dead-letters

A service wrote a record to the dead-letter topic of the source topic named in the alert (SPEC-0077):
the OMS did not apply that command or event. Look at the record in the oms-ui **Dead letters** view
(oms-core) or on `<topic>.<service>.DLT`, and at the exception in the service's logs. If the record
is valid and the cause is fixed, redrive it (oms-core commands); otherwise tell its sender. The
alert resolves 5 minutes after the last dead letter. A dead letter within 5 minutes after a service
restart can be missed, because its counter starts again from zero; the dashboard panel still shows it.

### oms-dead-letter-failures

The dead-letter topic itself refused a record, so it is neither applied nor parked. Check the
broker and that the `.DLT` topic exists and accepts writes; the service logs the refused record.
Treat records consumed meanwhile as possibly lost.

### oms-replication-lag

The read-only query service reads a replica more than 30 s behind the primary; blotters and
queries serve stale data, and `http://localhost:8093/actuator/health/replica` is `DOWN`. Check
`postgres-replica` (replication running, disk, load) and the primary's WAL sender. A replica that
cannot be read reports a lag of NaN, which does not fire this rule; the `replica` health indicator
reports that case.

### oms-leadership

A role is held by no oms-core instance or by more than one (SPEC-0048). No `OUTBOX_RELAY` holder:
nothing reaches Kafka. No `SCHEDULER` holder: end of day does not run. Two holders: duplicate
publication or a double end of day. Check the leadership logs of each instance and the database
locks; restart the instance that wrongly believes it is the leader. A normal failover is not an
alert: an instance that stops reporting leaves the window within a minute. Each oms-core instance
reports its own series because it sets the resource attribute `service.instance.id` (its host name,
the container id in compose), which Mimir turns into the label `instance`.

### oms-core-metrics-absent

Mimir has received nothing from oms-core for 2 minutes: oms-core is down, or its telemetry path
(OTLP to Alloy to Mimir) is broken. Every other oms-core rule is blind meanwhile. Check
`docker compose ps oms-core`, its health endpoint, then Alloy (`http://localhost:12345`).

### oms-sla-latency

The p99 of `time_to_ack` or of `oms_processing_time` was above its **provisional** limit (1 s and
250 ms) over the last 5 minutes; the alert's value is p99 divided by the limit, its `timer` label
says which. Look at the OMS Pipeline dashboard for the slow pipeline or task, and at the slow
traces. The limits are placeholders until NFR-006 has agreed targets; change them in `oms-rules.yml`.

### oms-calendar-coverage

A venue's trading calendar has holiday data for fewer than 30 more days
(`holidays-covered-until`, SPEC-0104). After that date, expiry and end of day treat every weekday as
a trading day. Add the next year's holidays to the venue in `trading-calendar.yml` (or the
`oms.trading-calendar.*` properties) and move `holidays-covered-until`.

### oms-unknown-venue

Orders named a venue without a trading calendar and used the default venue's calendar, so their
expiry and end-of-day close follow the wrong session. The WARN in oms-core's log names each order.
Configure the venue (SPEC-0104) or correct the sending client. `venue="OTHER"` means a value that
does not look like a MIC.

### oms-pretrade-config-refusals

Pre-trade limits (SPEC-0103) refused orders because reference data is missing, not because a limit
was exceeded: `no_limits` means the account has no limits row, `no_reference_price` means the
instrument has no reference price. Add the account's limits or the instrument's price. Refusals by
quantity, notional, exposure or currency are the limits working and do not alert.

## Checking it

`powershell -File oms-core/scripts/lgtm-smoke-test.ps1` sends traffic and checks that traces, logs and
metrics arrive (exit 0 when every check passes). Since SPEC-0082 it also checks:
- that pipeline spans sit below the HTTP and Kafka entry spans;
- that a correlation id finds the command and publish traces;
- the pipeline and task series in Mimir, and the `oms-pipeline` dashboard;
- since SPEC-0100 (`S100-AC-n`): the provisioned alert rules match `oms-rules.yml`, every rule's
  query runs and every rule is Normal (waiting up to 6 minutes), then one undecodable record on
  `commands` makes `oms-dead-letters` fire for oms-core and `alert-sink` log the notification.

At the end it runs `oms-core/scripts/dashboard-panel-check.ps1`, which runs every panel query of
the three dashboards and fails on an error, or on an empty panel that is not on its list of
rare-event panels. `oms-core/scripts/instrumentation-overhead.ps1` measures command latency under
load (500 orders) for before-and-after comparisons. See also
[NFR-007 Observability](../capabilities/non-functional-requirements/NFR-007-observability.md).
