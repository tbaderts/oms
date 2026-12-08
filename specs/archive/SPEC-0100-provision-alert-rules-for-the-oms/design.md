# Design — SPEC-0100: Provision alert rules for the OMS

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

Grafana 13.3.0 (root `docker-compose.yml`, service `grafana`) mounts
`./oms-core/grafana/provisioning` read-only at `/etc/grafana/provisioning` and
`./oms-core/grafana/dashboards` at `/etc/grafana/dashboards`. Today the provisioning folder holds
`datasources/oms.yml` (Mimir `oms-mimir`, Loki `oms-loki`, Tempo `oms-tempo`) and
`dashboards/oms.yml` (provider `oms`, folder **OMS**, `allowUiUpdates: false`). There is no
`alerting/` folder: no rules, contact points or notification policies.

Metrics reach Mimir only by OTLP push (Micrometer OTLP registry, `step: 15s`, Alloy → Mimir
`/otlp`). Mimir keeps names as sent (dots become underscores, no unit suffix) and promotes
`service.name` to the label `service_name`. The signals this ticket alerts on, all already exported:

| Signal | Meter (source) | Mimir series | Unit / notes |
|---|---|---|---|
| parked outbox rows | `oms.outbox.stuck` (`OutboxRelay`) | `oms_outbox_stuck{service_name="oms-core"}` | count of parked rows (DB-wide, every instance reports the same) |
| outbox backlog age | `oms.outbox.oldest.age` (`OutboxRelay#oldestPendingAgeSeconds`) | `oms_outbox_oldest_age` | seconds, 0 when empty |
| dead letters | `kafka.dead.letters{service,topic,side,exception}` (`DeadLetterMetrics`) | `kafka_dead_letters` | counter, **registered lazily on the first dead letter** |
| dead-letter publish failures | `kafka.dead.letters.failed{service,topic}` | `kafka_dead_letters_failed` | counter, lazy |
| replication lag | `oms.query.replication.lag` (`ReplicationLagMetrics`, profile `query`) | `oms_query_replication_lag{service_name="oms-query"}` | **milliseconds**, NaN when unreadable |
| leadership | `oms.leadership.held{role}` (`LeadershipMetrics`, roles `OUTBOX_RELAY`, `SCHEDULER`) | `oms_leadership_held` | 1/0 per instance |
| SLA timers | `oms.order.time_to_ack`, `oms.order.oms_processing_time` (`OrderSlaRecorder`) | `oms_order_time_to_ack_bucket`, `oms_order_oms_processing_time_bucket`, `…_count` | milliseconds |

The dashboards that show them: `oms-overview` panel 6 (SLA p99), 8 (outbox stuck), 9 (oldest
pending age), 12 (leadership held); `oms-pipeline` panel 21 (dead letters, oms-core only). There is
**no panel** for replication lag nor for dead letters across services / dead-letter failures.

**Closest existing example:** the SPEC-0038 dashboard provisioning and its test
`oms-core/src/test/java/org/example/oms/integration/GrafanaDashboardsTest.java`, which parses the
provisioning YAML with SnakeYAML and checks every `oms_*` metric a dashboard queries against the live
`MeterRegistry` of a booted oms-core (`extends AbstractFillFlowIntegrationTest`). The live checks are
in `oms-core/scripts/lgtm-smoke-test.ps1` (`Check-Dashboards`) and
`oms-core/scripts/dashboard-panel-check.ps1`. This design is a sibling of both.

Knowledge read: `infrastructure/observability.md`, `capabilities/order-sla-monitoring.md`,
`NFR-006-order-latency-measurement.md`, `architecture/technical-debt/technical-debt-register.md`
(TD-10), the batch brief, and the proposals of SPEC-0107, SPEC-0099, SPEC-0098 and SPEC-0097.

### Assumptions about earlier tickets (implementation order … 0099 → 0105 → **0100**)

- **SPEC-0107** moved `DeadLetterMetrics` into the shared library (working name `oms-kafka-errors`,
  package `org.example.kafka.errors`) with metric names and tags unchanged. The tests below import the
  constants `DeadLetterMetrics.DEAD_LETTERS` / `DEAD_LETTERS_FAILED` from wherever 0107 put the class.
- **SPEC-0099** delivered the redrive admin endpoints and the oms-ui **Redrive** buttons (Outbox and
  Dead letters tabs) and their KB procedure. The runbooks link to that procedure. If 0099 is not done,
  the runbooks point at the read-only admin endpoints instead (as the proposal says).
- **SPEC-0098** restricts the admin endpoints (and `/actuator/prometheus`, `/actuator/metrics`) to
  `oms-ops`. Nothing here depends on actuator: metrics arrive by OTLP push. The runbooks say redrive
  needs an `oms-ops` token.
- **SPEC-0097/0098** already made `lgtm-smoke-test.ps1` obtain a token for its order-creating calls.
  The checks added here use only Grafana's API (admin basic auth, as today) and the Kafka broker
  directly, so they need no OMS token.
- No earlier ticket renames or removes any of the meters in the table above, nor changes the
  `oms-overview` / `oms-pipeline` dashboards.

## Approach

Everything is configuration plus tests; no production Java changes.

```mermaid
flowchart LR
  files[oms-core/grafana/provisioning/alerting/*.yml] -->|mounted ro| grafana[Grafana 13.3.0]
  grafana -->|PromQL, every 30 s| mimir[(Mimir oms-mimir)]
  grafana -->|webhook POST| sink[alert-sink<br/>OMS_ALERT_WEBHOOK_URL]
  sink -->|stdout| logs[docker logs / Loki]
  test1[AlertRulesProvisioningTest] -.parses.-> files
  test2[AlertRuleEvaluationTest<br/>promtool container] -.generated rules + synthetic series.-> files
  test3[AlertingProvisioningContainerTest<br/>grafana container] -.provisions + restarts.-> files
  smoke[lgtm-smoke-test.ps1 Check-Alerting] -.API.-> grafana
```

### 1. Provisioning files (new folder `oms-core/grafana/provisioning/alerting/`)

Already inside the mounted provisioning directory, so `docker-compose.yml` needs no new volume.

- `oms-rules.yml`: one rule group `oms` in folder **OMS**, `interval: 30s`, the eight rules below,
  and a `deleteRules:` list (initially empty). **Convention:** a rule removed from `groups` is listed
  under `deleteRules` by uid (Grafana's file provisioner creates and updates but does not delete a
  rule that merely disappears from a file). `AlertRulesProvisioningTest` enforces that no uid is in
  both lists; `AlertingProvisioningContainerTest` proves the removal works.
- `oms-contact-points.yml`: contact point `oms-webhook` (one webhook receiver, uid `oms-webhook`,
  `url: ${OMS_ALERT_WEBHOOK_URL}`).
- `oms-policies.yml`: the org's notification policy tree: root receiver `oms-webhook`, one route
  matching `grafana_folder = OMS` to `oms-webhook`.

Every rule is shaped the same way: query `A` (instant PromQL on `oms-mimir`, returning the measured
value, never a filtered/empty result for "healthy"), and `C`, a server-side **threshold** expression
on `A`. The rule's threshold lives in `C` and only there, so it can be read off the file and the
evaluation test derives the same condition mechanically. Rules provisioned from files have
provenance `file` and are read-only in the UI.

Full shape of one rule (the others differ only in the fields in the table):

```yaml
apiVersion: 1
groups:
  - orgId: 1
    name: oms
    folder: OMS
    interval: 30s
    rules:
      - uid: oms-outbox-stuck
        title: OMS outbox stuck
        condition: C
        data:
          - refId: A
            relativeTimeRange: { from: 600, to: 0 }
            datasourceUid: oms-mimir
            model:
              refId: A
              instant: true
              range: false
              expr: max(oms_outbox_stuck{service_name="oms-core"})
          - refId: C
            datasourceUid: __expr__
            model:
              refId: C
              type: threshold
              expression: A
              conditions:
                - evaluator: { type: gt, params: [0] }
        for: 1m
        noDataState: OK          # oms-core gone is oms-core-metrics-absent's job
        execErrState: Error
        labels:
          severity: critical
        annotations:
          summary: "{{ $values.A }} outbox row(s) parked; later rows of their aggregates are held back"
          description: >-
            OutboxRelay parked a row it could not publish (oms_outbox_stuck > 0 for 1 min).
            Downstream consumers stop receiving that order's events until it is redriven.
          runbook_url: https://github.com/tbaderts/oms/blob/main/oms-knowledge-base/infrastructure/observability.md#oms-outbox-stuck
          __dashboardUid__: oms-overview
          __panelId__: "8"
deleteRules: []
```

The rule set (thresholds are the approved proposal values; SLA values are marked **provisional** in
the description annotation and in the KB):

| uid / title | Query `A` (instant) | `C` | for | noData | severity | panel |
|---|---|---|---|---|---|---|
| `oms-outbox-stuck` / OMS outbox stuck | `max(oms_outbox_stuck{service_name="oms-core"})` | gt 0 | 1m | OK | critical | oms-overview 8 |
| `oms-outbox-backlog-age` / OMS outbox backlog age | `max(oms_outbox_oldest_age{service_name="oms-core"})` | gt 60 | 2m | OK | critical | oms-overview 9 |
| `oms-dead-letters` / OMS dead letters | `sum by (service_name, topic) (kafka_dead_letters{service_name=~"oms-core\|oms-streaming-service\|oms-exchange-simulator"} - (kafka_dead_letters{…same…} offset 5m or kafka_dead_letters{…same…} * 0))` | gt 0 | 0s | OK | warning | oms-overview 17 (new) |
| `oms-dead-letter-failures` / OMS dead-letter publish failures | same as above on `kafka_dead_letters_failed` | gt 0 | 0s | OK | critical | oms-overview 17 (new) |
| `oms-replication-lag` / OMS query replica lagging | `max(oms_query_replication_lag{service_name="oms-query"}) / 1000` | gt 30 | 2m | OK | warning | oms-overview 16 (new) |
| `oms-leadership` / OMS leadership not held exactly once | `abs(sum by (role) (last_over_time(oms_leadership_held{service_name="oms-core"}[1m])) - 1)` | gt 0 | 1m | OK | critical | oms-overview 12 |
| `oms-core-metrics-absent` / OMS core metrics absent | `count(last_over_time(oms_leadership_held{service_name="oms-core"}[1m])) or on() vector(0)` | lt 1 | 2m | Alerting | critical | oms-overview 12 |
| `oms-sla-latency` / OMS SLA latency breach | see below | gt 1 | 0s | OK | warning | oms-overview 6 |

Notes on the less obvious queries:

- **Dead letters.** The counters exist only after the first dead letter, so `increase()` would miss
  the very first one (the series' first sample is already 1). The query is "value now minus value
  5 min ago, or 0 if the series did not exist then", per full label set, then summed per
  `service_name, topic`: it counts the first-ever dead letter too, and resolves 5 min after the last
  one. Labels on the alert: `service_name`, `topic`, `severity`.
- **Leadership.** `last_over_time(…[1m])` keeps only instances that reported in the last minute
  (OTLP push leaves no staleness marker, so a stopped instance's last `1` would otherwise linger
  for Mimir's 5-min lookback and read as "2 holders" during a normal failover). One alert instance
  per `role` (`OUTBOX_RELAY`, `SCHEDULER`); a value of 1 or more means 0 or ≥ 2 holders. Summary:
  "role {{ $labels.role }} is not held by exactly one oms-core instance".
- **Metrics absent** keys on `oms_leadership_held`, which oms-core registers unconditionally at
  startup; `or on() vector(0)` turns absence into 0, so the rule never sees NoData.
- **SLA latency.** One multi-dimensional rule, one alert instance per timer, value = p99 divided by
  its provisional limit (so `C` is simply gt 1 and each limit is a single number in the file):

  ```promql
  label_replace(
      histogram_quantile(0.99, sum by (le) (rate(oms_order_time_to_ack_bucket{service_name="oms-core"}[5m]))) / 1000
    and on() sum(increase(oms_order_time_to_ack_count{service_name="oms-core"}[5m])) > 0,
    "timer", "time_to_ack", "", "")
  or
  label_replace(
      histogram_quantile(0.99, sum by (le) (rate(oms_order_oms_processing_time_bucket{service_name="oms-core"}[5m]))) / 250
    and on() sum(increase(oms_order_oms_processing_time_count{service_name="oms-core"}[5m])) > 0,
    "timer", "oms_processing_time", "", "")
  ```

  No order in the window → empty result → NoData → `OK`. Summary: "p99 {{ $labels.timer }} is
  {{ $values.A }}× its provisional limit (time_to_ack 1 s, oms_processing_time 250 ms, 5 min)".

### 2. Contact point, policy and the local sink

```yaml
# oms-contact-points.yml
apiVersion: 1
contactPoints:
  - orgId: 1
    name: oms-webhook
    receivers:
      - uid: oms-webhook
        type: webhook
        disableResolveMessage: false
        settings:
          url: ${OMS_ALERT_WEBHOOK_URL}
          httpMethod: POST
```

```yaml
# oms-policies.yml
apiVersion: 1
policies:
  - orgId: 1
    receiver: oms-webhook
    group_by: [grafana_folder, alertname]
    group_wait: 10s
    group_interval: 1m
    repeat_interval: 4h
    routes:
      - receiver: oms-webhook
        object_matchers:
          - [grafana_folder, "=", OMS]
```

`docker-compose.yml`:
- `grafana.environment` gains
  `OMS_ALERT_WEBHOOK_URL=${OMS_ALERT_WEBHOOK_URL:-http://alert-sink:8080/}` (Grafana expands
  environment variables in provisioning files). A real channel is plugged in by setting the variable.
- New service `alert-sink`: image `mendhak/http-https-echo` pinned to a numbered tag (current major
  at implementation time, never `latest`), `HTTP_PORT=8080`, on `app-net`, no published port. It
  answers 200 and logs every request with its JSON body to stdout, which `docker logs alert-sink`
  shows (and Alloy already ships infrastructure stdout to Loki). It exists only so the stack works
  without configuration and AC-4 can see the notification.
- The existing comment block above `grafana` names the alerting provisioning (SPEC-0100).

### 3. Dashboards (links target the panel that shows the signal)

`oms-overview.json` gains two panels at the bottom (`y: 47`, next to Retention):
- id 16 "Query replication lag", timeseries, unit `ms`,
  `max(oms_query_replication_lag{service_name="oms-query"})`, threshold line at 30000.
- id 17 "Dead letters by service (5 min)", timeseries, unit `short`, two targets:
  `sum by (service_name, topic) (increase(kafka_dead_letters[5m])) or on() vector(0)` and the same on
  `kafka_dead_letters_failed`.

`dashboard-panel-check.ps1`: add "Dead letters by service (5 min)" to `$MayBeEmpty`.
`GrafanaDashboardsTest#everyOmsMetricInTheDashboardsExists` must accept `oms_query_replication_lag`,
which only the `query` profile registers: it uses the shared known-meter helper below.

### 4. Tests

- **`KnownMeters`** (new, `oms-core/src/test/java/org/example/oms/testsupport/KnownMeters.java`):
  `Set<String> of(MeterRegistry live)` = Prometheus-style names (`.`/`-` → `_`) of the live registry,
  plus a `SimpleMeterRegistry` on which `new ReplicationLagMetrics(mock(ReplicationHealthIndicator))`
  is bound and `new DeadLetterMetrics(registry, "x")` has called `deadLettered(...)` and
  `deadLetterFailed(...)` once. Used by `GrafanaDashboardsTest` and `AlertRulesProvisioningTest`.
- **`AlertRulesProvisioningTest`** (new, `org.example.oms.integration`,
  `extends AbstractFillFlowIntegrationTest`, so it runs in `integrationTest`): parses the three
  files with SnakeYAML; creates a live order first (as `GrafanaDashboardsTest` does) so the SLA timers
  exist. A static helper `unknownMetrics(Path rulesFile, Set<String> known)` extracts every
  `[a-z_]+` identifier followed by `{` or `[` or `)` in each `A` expr that is not a PromQL function or
  keyword, strips `_bucket|_count|_sum|_max`, and returns those not in `known`.
- **`AlertRuleEvaluationTest`** (new, `@Tag("integration")`, plain JUnit + Testcontainers, no Spring):
  generates a Prometheus rules file from `oms-rules.yml` — per rule
  `alert: <uid>`, `expr: (<A expr>) <op> <param>` (op from `C`: `gt` → `>`, `lt` → `<`),
  `for: <for>`, `labels: <labels>` — copies it and the hand-written fixture
  `oms-core/src/test/resources/alerting/rule-tests.yml` (input series + expected alerts,
  `evaluation_interval: 30s`, series interval 15s) into a `prom/prometheus:v3.5.0` container
  (entrypoint `promtool`, command `test rules /work/rule-tests.yml`), waits for exit and asserts exit
  code 0, putting promtool's output in the failure message.
- **`AlertingProvisioningContainerTest`** (new, `@Tag("integration")`): a `grafana/grafana` container
  whose tag the test reads from `docker-compose.yml` (so it is always the compose version), with
  `datasources/oms.yml` and the three alerting files copied into `/etc/grafana/provisioning/…` and
  `OMS_ALERT_WEBHOOK_URL=http://example.invalid/`. It does not need Mimir: the API checks below do not
  evaluate queries. Restart = `restartContainerCmd` through the container's Docker client, then wait
  for `/api/health`.
- **`lgtm-smoke-test.ps1`**: new function `Check-Alerting`, run after `Check-PipelineTelemetry`
  (traffic exists by then), results labelled `S100-AC-n`; `alert-sink` is added to the services
  `Wait-StackHealthy` brings up; the header comment lists SPEC-0100.

## Contract Changes

None — no OpenAPI path or schema, no Avro schema, no topic changes. The only new "interface" is the
Grafana provisioning file format and the `OMS_ALERT_WEBHOOK_URL` environment variable (shown above),
both additive.

## Data & Persistence

None — no table, entity or Liquibase changelog. Grafana stores provisioned rules in its own
`grafana-storage` volume, reconciled from the files at each start.

## Events & Messaging

None — no new events, outbox messages or topics. The AC-4 smoke check writes one undecodable record
to the existing `commands` topic; oms-core's existing error policy dead-letters it to
`commands.oms-core.DLT` (SPEC-0077). Nothing consumes alert notifications inside the OMS.

## Domain, State & Orchestration

None — no order state, task pipeline, validation or API error changes. Alert states are Grafana's
(Normal → Pending → Firing → Normal); `for` gives the pending period per rule as in the table.

## Alternatives & Decisions

- **Decision (main): Grafana-managed rules provisioned from files, threshold in a server-side
  expression, checked three ways (parse test, promtool evaluation test, Grafana container test) plus
  the live smoke test.** Rejected: *Mimir ruler + Alertmanager* (Prometheus-format rules loaded into
  Mimir). It would make the rules directly `promtool`-testable, but needs the Mimir ruler and an
  Alertmanager configured (new storage and config, more containers), and the proposal and AC-1 ask
  for Grafana-provisioned rules in folder OMS with dashboard links. Also rejected: *proving AC-5 on
  the live stack* by pushing synthetic series into Mimir: slow (pending periods of minutes), and it
  would pollute the real series every dashboard and rule reads.
- **Threshold kept out of the PromQL.** `A` returns the value; `C` compares. Rejected: putting the
  comparison in PromQL (`… > 0`), which makes a healthy rule return an empty result, i.e. NoData,
  contradicting AC-3's "Normal, not NoData". The evaluation test rebuilds `(A) op threshold`.
- **Dead-letter query as "now minus 5 min ago, or 0".** Rejected: `increase()` alone (misses the
  first-ever dead letter of a service, because the counter is registered with value 1); Mimir's
  OTLP created-timestamp zero ingestion (infrastructure-wide behaviour change for one rule).
- **One SLA rule with normalised ratio.** AC-1 wants one SLA rule; two timers with different limits
  share one threshold by dividing each p99 by its limit. Rejected: two rules (contradicts AC-1) or
  a math expression `$A > 1000 || $B > 250` (not mechanically convertible for the promtool test).
- **Local webhook sink `alert-sink` (`mendhak/http-https-echo`, pinned).** New infrastructure
  component (P-17). Needed because the proposal requires the stack to work without configuration and
  AC-4 requires observing a delivered notification; the image only echoes and logs requests.
  Rejected: no default URL (Grafana logs delivery errors every evaluation and AC-4 is unprovable);
  pointing at an OMS service (would need a new endpoint in production code).
- **Test-only Docker images `prom/prometheus:v3.5.0` (promtool) and `grafana/grafana:<compose tag>`**
  for the integration tests (P-17): no new Gradle dependency — Testcontainers' `GenericContainer` is
  already on oms-core's test classpath. Rejected: installing promtool on the host (not reproducible on
  Windows and CI); a hand-written PromQL evaluator in Java.
- **Deleting rules via `deleteRules`** rather than relying on Grafana to drop rules that vanish from a
  file (it does not). The parse test guards the convention.
- **Two new dashboard panels** so every rule links to a panel that shows its signal (replication lag
  and cross-service dead letters had none). Rejected: linking those rules to a dashboard without a
  panel id (weaker than the proposal's "link to the dashboard panel").
- **No change to `specs/config.json`, `settings.gradle`, root aggregate tasks or
  `.github/workflows/build.yml`.** The new tests run in oms-core's existing `integrationTest` task.
- **Changed during implementation: three more rules, for the SPEC-0103 / SPEC-0104 metrics**, because
  those tickets were implemented after this design was written and asked this ticket to alert on
  their signals (SPEC-0104 verification Follow-ups; SPEC-0103 proposal "Alert rules on limit
  refusals — SPEC-0100"). The eight rules of AC-1 are unchanged; the three are additive, built the
  same way (value in `A`, threshold in `C`), and covered by the same parse, promtool and smoke tests:

  | uid / title | Query `A` (instant) | `C` | for | noData | severity | panel |
  |---|---|---|---|---|---|---|
  | `oms-calendar-coverage` / OMS trading calendar running out | `min by (venue) (oms_trading_calendar_coverage_days{service_name="oms-core"})` | lt 30 | 5m | OK | warning | oms-overview 18 (new) |
  | `oms-unknown-venue` / OMS orders on an unknown venue | `sum by (venue) (oms_trading_calendar_unknown_venue{service_name="oms-core"} - (… offset 15m or … * 0))` (lazy counter, as dead letters) | gt 0 | 0s | OK | warning | oms-overview 19 (new) |
  | `oms-pretrade-config-refusals` / OMS orders refused for missing limit data | `sum by (limit) (increase(oms_pretrade_limit_refusals{service_name="oms-core", limit=~"no_limits\|no_reference_price"}[15m]))` | gt 0 | 0s | OK | warning | oms-overview 19 (new) |

  Only the refusals that mean missing reference data (an account without a limits row, an
  instrument without a reference price) alert; a quantity, notional, exposure or currency refusal is
  the limit doing its job and stays a dashboard number. The counter is registered at zero for every
  limit type, so `increase()` suffices. Mimir names: OTLP counters carry no `_total` suffix
  (`oms_pretrade_limit_refusals`, as `kafka_dead_letters`). New panels 18 "Trading calendar coverage
  (days)" and 19 "Unknown venues and pre-trade data refusals (15 min)" sit below 16/17 at `y: 54`;
  19 joins `$MayBeEmpty` in `dashboard-panel-check.ps1` (the unknown-venue counter is lazy).
  Rejected: alerting on every refusal type (noise from correct business refusals); leaving the
  signals to a later ticket (both tickets named this one as the place).
- **Changed during implementation: `oms-core/build.gradle` declares `inputs.dir('grafana')` on
  `integrationTest`**, because the T-6 mutation check showed the task stayed UP-TO-DATE after a
  rules-file edit (the files are read from the working directory, not the classpath), so `check`
  could pass on stale results. One line; no dependency, task or source-set change (P-18 unaffected).
  Also: the test-only helper `org.example.oms.service.calendar.TradingCalendarTestMeters` registers
  the coverage gauge and unknown-venue counter for `KnownMeters`, whose registration methods are
  package-private.
- **Changed during verify (review finding 1): oms-core sets the OTLP resource attribute
  `service.instance.id`** (`OMS_INSTANCE_ID`, else `HOSTNAME`, else `COMPUTERNAME`) in
  `application.yml`, because without it every oms-core instance wrote the same Mimir series and the
  leadership rule could not count two holders (nor, with several instances, reliably zero). Mimir
  maps it to the label `instance`. Config only; `TelemetryConfigurationTest` asserts it. Per-instance
  series made the dashboards' `sum` over database-wide gauges (`oms_orders_by_state`,
  `oms_outbox_pending`, `oms_outbox_stuck`, `oms_retention_eligible`, which every instance reports
  identically) count each instance, so those panels (oms-overview, oms-pipeline) now use `max`
  (re-review finding 1). After a container is recreated its old series linger for Mimir's 5-min
  lookback; `max` and the rules' `last_over_time(…[1m])` are not affected by that.
  Also from the review: panels 17 and 19 count dead letters and unknown venues the way the rules do
  (first occurrence included), the AC-2 metric extractor also finds bare selectors, and
  `AlertRulesProvisioningTest` pins the uid list and requires retired uids under `deleteRules`.

## Risks & Mitigations

- **SLA rule fires on a cold stack** (first orders after JVM start may have a slow p99). Mitigation:
  the AC-3 smoke check waits up to 6 min for all rules to be Normal before failing (the 5-min window
  rolls the warm-up out); thresholds are provisional and documented as such.
- **Folder "OMS" shared by dashboards and rules.** Both provisioners look the folder up by title;
  the smoke test asserts the rules and dashboards are in the same folder. If Grafana 13.3 created a
  duplicate folder, the fix is a fixed folder uid in the dashboard provider (`folderUid: oms`).
- **Grafana alerting file format or env interpolation differs in 13.3.** `AlertingProvisioningContainerTest`
  runs the exact compose image and fails on either, including the resolved webhook URL.
- **Counter reset after a service restart** can mask a dead letter within 5 min of the restart (new
  value minus old value is negative). Residual, accepted; the dashboard panel still shows it.
- **NaN replication lag** (replica unreadable) does not fire the lag rule; the `replica` health
  indicator already reports it `DOWN`. Out of scope (no new metric), noted in the runbook.
- **Notification noise in the local stack** — none reaches a person: the default target is the
  sink.
- **Leadership false positive during failover** — contained by the 1-min `last_over_time` window and
  `for: 1m`; the evaluation test has a failover case.
- **Grafana's provisioning replaces the whole notification policy tree** of org 1. Acceptable: the
  stack has no other policies; documented in the KB.

## Test Strategy

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | e2e (compose stack) | `lgtm-smoke-test.ps1` → `Check-Alerting` (`S100-AC-1`) | `GET /api/v1/provisioning/alert-rules` returns exactly the eight uids, each with `folderUID` of the folder titled OMS (via `/api/folders`), `provenance: file`, label `severity` ∈ {critical, warning} and annotations `summary`, `description`, `runbook_url`, `__dashboardUid__` |
| AC-1 | integration | `AlertingProvisioningContainerTest#rulesAreProvisionedReadOnlyInFolderOms` | same assertions against a Grafana container provisioned from the repository files; contact point `oms-webhook` has the URL from the environment |
| AC-2 | integration | `AlertRulesProvisioningTest#everyRuleQueriesAKnownMetric` | every metric in every `A` expr is in `KnownMeters.of(meterRegistry)` (live oms-core + `ReplicationLagMetrics` + `DeadLetterMetrics`) |
| AC-2 | integration | `AlertRulesProvisioningTest#everyRuleUsesMimirAndIsRoutedToTheContactPoint` | every non-`__expr__` query has `datasourceUid: oms-mimir`; every group's folder is OMS; the policy has a route `grafana_folder = OMS` whose receiver is the contact point `oms-webhook` defined in `oms-contact-points.yml` (and root receiver too) |
| AC-2 | integration | `AlertRulesProvisioningTest#anUnknownMetricFailsTheCheck` | `unknownMetrics` on fixture `src/test/resources/alerting/unknown-metric-rules.yml` (queries `oms_no_such_metric`) reports it; on the real file reports nothing |
| AC-2 | integration | `AlertRulesProvisioningTest#noRuleIsBothProvisionedAndDeleted` | uids are unique, and no uid in `groups` appears in `deleteRules` |
| AC-3 | e2e (compose stack) | `lgtm-smoke-test.ps1` → `Check-Alerting` (`S100-AC-3`) | each rule's `A` runs through `/api/ds/query` on `oms-mimir` without error; `/api/prometheus/grafana/api/v1/rules` shows every OMS rule `state: inactive` (Normal) and `health: ok`, or `health: nodata` only for rules whose file `noDataState` is `OK`; waits up to 6 min; runs before AC-4 |
| AC-4 | e2e (compose stack) | `lgtm-smoke-test.ps1` → `Check-Alerting` (`S100-AC-4`) | `docker exec broker` pipes one non-Avro line into `kafka-console-producer --bootstrap-server broker:29092 --topic commands`; within 180 s the rules API shows `oms-dead-letters` `firing` with an alert labelled `service_name="oms-core"`, `severity="warning"`; `docker logs alert-sink --since <start>` contains a POST body naming `OMS dead letters` |
| AC-5 | integration | `AlertRuleEvaluationTest#rulesFireOnlyWhenTheirThresholdIsCrossed` | promtool exit 0 over the fixture cases: `oms_outbox_stuck` 0 → none, 1 for 2 m → firing; oldest age 30 → none, 90 for 3 m → firing; lag 10000 ms → none, 45000 ms for 3 m → firing; `OUTBOX_RELAY` held 1+0 → none, 0+0 → firing, 1+1 → firing, failover (instance a stops, b takes over) → none; oms-core series present → none, absent 4 m → firing; SLA p99 ≈ 2 s → firing, ≈ 100 ms → none, no orders → none; first-ever dead letter → firing, flat counter → none |
| AC-6 | integration | `AlertingProvisioningContainerTest#rulesFollowTheFilesAfterARestart` | after copying a modified `oms-rules.yml` (one rule removed and listed in `deleteRules`, one title changed) and restarting the container, the provisioning API lists exactly the file's rules with the new title, and the removed uid returns 404 |
| AC-6 | integration | `AlertingProvisioningContainerTest#editingAProvisionedRuleIsRefused` | a ruler-API update of a provisioned rule (`POST /api/ruler/grafana/api/v1/rules/<folderUid>`, what the UI sends) is answered 4xx, and the rule is unchanged afterwards |
| AC-7 | doc check | `node tools/okf-check/okf-check.mjs oms-knowledge-base` + review | passes; the four pages name the rules and thresholds; "no alerts" wording gone |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No OpenAPI or Avro change. |
| P-02 | Specification before code, generated models only | n/a | No API or message change; no models. |
| P-03 | Never edit generated code | comply | Nothing under `build/generated*` is touched. |
| P-04 | Contracts evolve compatibly | n/a | No contract change. |
| P-05 | Every state change is recorded in the event log | n/a | No order state change. |
| P-06 | Kafka only through the transactional outbox | n/a | No production Kafka code; the smoke test's raw record is test tooling, not the command path. |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change. |
| P-08 | Concurrency and idempotency are explicit | n/a | No order updates or command handling change. |
| P-09 | Commands and queries stay separate | n/a | No API change. |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No transitions. |
| P-11 | Layering and conventions | comply | Follows the SPEC-0038 pattern: provisioning under `oms-core/grafana/provisioning`, a SnakeYAML parse test beside `GrafanaDashboardsTest`, live checks in `lgtm-smoke-test.ps1`. |
| P-12 | Jackson 3 only | comply | New tests use `tools.jackson.databind.json.JsonMapper` for Grafana API JSON; SnakeYAML for YAML as today. |
| P-13 | Errors and validation follow the framework specs | n/a | No API errors or validation. |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC maps to a test above; the parse and evaluation tests are written before the rule files. |
| P-15 | Observability | comply | This is observability: alerts on exported metrics only, no new metric; every rule links its panel and runbook. |
| P-16 | Security | comply | Webhook URL from `OMS_ALERT_WEBHOOK_URL`; no secret in files; Grafana admin password stays an env var; `alert-sink` publishes no host port. |
| P-17 | Simplicity and dependencies | comply | No Gradle dependency. New `alert-sink` container and test-only images `prom/prometheus` (promtool) and `grafana/grafana` are recorded with rejected alternatives in Alternatives & Decisions. |
| P-18 | Modules build standalone | comply | oms-core only (plus root compose); tests run in its existing `integrationTest`; no build files change. |
| P-19 | Documentation follows behaviour | comply | KB pages below updated in this ticket; okf-check passes. |

## Knowledge Base Updates

- `infrastructure/observability.md`: new `## Alerts` section — the provisioning files, the
  `deleteRules` convention, the contact point / `OMS_ALERT_WEBHOOK_URL` / `alert-sink`, the rule
  table (uid, condition, pending, severity) and one runbook subsection per rule whose heading is the
  rule uid (`### oms-outbox-stuck` …, the `runbook_url` anchors). The dead-letter and outbox runbooks
  describe the SPEC-0099 redrive (admin endpoint and oms-ui Redrive buttons, `oms-ops` token per
  SPEC-0098). Sources add the three alerting files. Dashboards list gains the two new panels.
- `capabilities/order-sla-monitoring.md`: "no alerts" replaced by the SLA rule and its provisional
  thresholds (p99 `time_to_ack` > 1 s, `oms_processing_time` > 250 ms, 5 min, ≥ 1 order).
- `capabilities/non-functional-requirements/NFR-006-order-latency-measurement.md`: status names the
  provisional alert thresholds; agreed targets still open.
- `capabilities/non-functional-requirements/NFR-007-observability.md`: mentions alerting if the page
  lists observability capabilities.
- `architecture/technical-debt/technical-debt-register.md`: TD-10 narrowed to the `leg` half (alert
  rules done, SPEC-0100).
- `infrastructure/local-docker-stack.md`: the `alert-sink` service and `OMS_ALERT_WEBHOOK_URL`.
- Outside the KB (plan task, same ticket): `CLAUDE.md` Monitoring section gets one bullet for the
  OMS alert rules and the webhook variable.
