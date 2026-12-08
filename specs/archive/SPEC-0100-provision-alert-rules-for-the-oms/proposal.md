# Proposal — SPEC-0100: Provision alert rules for the OMS

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The OMS already measures the conditions that need an operator, but nothing tells anyone when they
happen. Grafana (13.3, root `docker-compose.yml`) provisions datasources and three dashboards from
`oms-core/grafana/provisioning` and `oms-core/grafana/dashboards`, and **no alert rules, contact
points or notification policies** at all. Today:

- **Stuck outbox.** A row the relay could not publish is parked (`OutboxRelay`) and holds every later
  row of its aggregate back. It shows only as `oms_outbox_stuck` and `oms_outbox_oldest_age` on the
  OMS Overview dashboard. Downstream consumers (streaming service, UI, venues) stop getting that
  order's events while nobody knows.
- **Dead letters.** `kafka.dead.letters` / `kafka.dead.letters.failed` count records written to (or
  refused by) a dead-letter topic in oms-core, oms-streaming-service and oms-exchange-simulator
  (SPEC-0077). A dead-lettered command is a client or venue message the OMS did not apply.
- **Replication lag.** The read-only query service (SPEC-0021) reports `oms.query.replication.lag`
  and turns its health `DOWN` above `oms.query.max-replication-lag` (30 s), but only a load balancer
  probing `/actuator/health/replica` would see it; blotters silently serve stale data.
- **Relay leadership.** Exactly one oms-core instance must hold `OUTBOX_RELAY` (and `SCHEDULER`)
  (SPEC-0048, `oms.leadership.held{role}`). With no holder, nothing reaches Kafka and end of day does
  not run; this too is only a dashboard panel.
- **SLA breaches.** The SLA timers (`oms.order.time_to_ack`, `oms_processing_time`, …) have
  dashboards but no alerts; [NFR-006](../../../oms-knowledge-base/capabilities/non-functional-requirements/NFR-006-order-latency-measurement.md)
  says "numeric targets not yet agreed" and [Order SLA Monitoring](../../../oms-knowledge-base/capabilities/order-sla-monitoring.md)
  lists "no alerts" as a known gap.

This is technical debt **TD-10** ("Breaches are only seen by looking") and review finding **O-1**
(review 2026-12-04, ticket 6). Doing nothing means every one of these failures is found by a user
complaint or a lucky glance at a dashboard, after the damage (lost or late order events, stale
blotters, missed end of day) is done.

## What Changes

- Grafana provisions, from files in the repository, an **OMS** alert-rule folder with rules for:
  stuck outbox, outbox backlog age, dead letters (any service), dead-letter publish failures,
  replica replication lag, relay/scheduler leadership (none or more than one holder), oms-core
  metrics absent, and SLA latency breaches. Rules are read-only in the Grafana UI, like the
  dashboards.
- Each rule carries a `severity` label (`critical` / `warning`), a summary and a description
  annotation, a link to the dashboard panel that shows the signal, and a runbook annotation pointing
  at the knowledge base (and, for dead letters and parked outbox rows, at the redrive admin API/UI
  delivered by SPEC-0099).
- Grafana provisions one contact point and a notification policy that routes every OMS rule to it.
  The contact point is a webhook whose URL comes from an environment variable in
  `docker-compose.yml`, so a real channel can be plugged in without a code change.
- The LGTM smoke test gains checks that the rules are loaded, that every rule's query evaluates
  without error against Mimir, and that an induced dead letter makes its rule fire.
- Knowledge base: the SLA capability, NFR-006, the observability page and the technical-debt
  register describe the alerts and their thresholds; TD-10's alerting half is closed.
- No change to any API, Avro schema, table, topic or metric name. Not **BREAKING** for anyone.

## Scope

### In scope

- Grafana alert-rule, contact-point and notification-policy provisioning files under
  `oms-core/grafana/provisioning/alerting/` (already mounted into the Grafana container).
- The rule set in "What Changes", with thresholds as listed under Open Questions, configurable by
  editing the provisioning file.
- A unit/integration test that parses the provisioning files (like `GrafanaDashboardsTest`) and
  checks every rule against the meters oms-core actually registers.
- Smoke-test checks against the running compose stack.
- Knowledge-base updates listed under Impact.

### Out of scope

- **Delivery to a real paging channel** (Slack, e-mail, PagerDuty, on-call rotation). Only the
  webhook hook-up point is provisioned; choosing and configuring a channel is an ops follow-up.
- **Agreeing business SLA targets.** Thresholds here are provisional defaults (see Open Questions);
  formal targets in NFR-006 are a product decision.
- **Populating `leg`** to separate client and market orders (the other half of TD-10).
- **Redrive of parked outbox rows and dead letters** — SPEC-0099. This ticket only links to it.
- **New metrics.** Only signals that are already exported are alerted on; a gap found in design
  becomes its own ticket.
- Alerts for other health panels (event-log gaps, command-log write failures, end-of-day failures,
  JVM/HTTP/Kafka consumer lag) — candidates for a later ticket.
- Securing Grafana or actuator access — SPEC-0097 / SPEC-0098.
- Alerting in the planned Cozystack deployment; this ticket targets the root compose stack.

## Acceptance Criteria

- **AC-1** — Given the compose stack is started from the repository, when Grafana's provisioning
  API (`/api/v1/provisioning/alert-rules`) is queried, then it returns, in the folder **OMS**, one
  provisioned (non-editable) rule each for stuck outbox, outbox backlog age, dead letters,
  dead-letter publish failure, replication lag, leadership, oms-core metrics absent and SLA latency,
  and each has a `severity` label, `summary`, `description`, `runbook_url` and a dashboard link
  annotation.
- **AC-2** — Given the alert-rule provisioning files in the repository, when the test that parses
  them runs, then every metric name a rule queries is one oms-core registers (or, for
  `kafka_dead_letters*` and `oms_query_replication_lag`, one the named service registers), every
  rule's datasource uid is `oms-mimir`, and every rule is routed by the notification policy to the
  provisioned contact point; a rule that references an unknown metric fails the test.
- **AC-3** — Given the stack is running with no fault, when every rule's query is evaluated against
  Mimir through Grafana, then none returns an error and every rule is in state `Normal` (not
  `Error`, not `NoData` except where the rule declares NoData as OK).
- **AC-4** — Given the stack is running, when a command that cannot be decoded is put on the
  oms-core command topic so it is dead-lettered, then the dead-letter rule is `Firing` in Grafana's
  alert state API within 3 minutes, with labels `service_name="oms-core"` and
  `severity="warning"`, and the contact point's webhook target receives a notification naming that
  rule.
- **AC-5** — Given a rule's condition, when the metric series crosses its threshold for the rule's
  pending period, then the rule fires; when it does not, the rule stays `Normal`. Proven per rule by
  a rule-evaluation test with synthetic series for: `oms_outbox_stuck > 0`, oldest outbox age above
  its limit, replication lag above 30 s, `OUTBOX_RELAY` held by 0 and by 2 instances, oms-core
  series absent, and SLA p99 above its limit.
- **AC-6** — Given the alerting provisioning is changed in the repository, when Grafana restarts,
  then the rules in Grafana match the files (a rule removed from the file is removed from Grafana),
  and editing a rule in the UI is refused.
- **AC-7** — Given the change is done, when `node tools/okf-check/okf-check.mjs oms-knowledge-base`
  runs, then it passes, and the SLA capability, NFR-006, the observability page and TD-10 name the
  alert rules and their thresholds instead of "no alerts".

## Impact

| Area | Impact |
|---|---|
| Modules | oms-core (Grafana provisioning, test, smoke script), oms-knowledge-base; root `docker-compose.yml` gets one environment variable for the contact-point URL |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none (AC-4 only uses the existing command and dead-letter topics) |
| Consumers (oms-ui, downstream) | none; operators gain alerts |
| Knowledge base | `capabilities/order-sla-monitoring.md`, `capabilities/non-functional-requirements/NFR-006-order-latency-measurement.md`, `infrastructure/observability.md`, `architecture/technical-debt/technical-debt-register.md` (TD-10), possibly `capabilities/non-functional-requirements/NFR-007-observability.md` |

## Open Questions

- [resolved] Where do notifications go? → assumption: a provisioned webhook contact point whose URL
  is `${OMS_ALERT_WEBHOOK_URL}` (compose default: a local sink, so the stack works without
  configuration); a real channel is an ops follow-up. **Confirm at approval** if a specific channel
  is required now.
- [resolved] SLA thresholds, since NFR-006 has no agreed targets → assumption, provisional and
  marked as such in the rule and the KB: `warning` when p99 `time_to_ack` > 1 s or p99
  `oms_processing_time` > 250 ms over 5 min with at least one order in the window. Cheap to change
  in one file. **Confirm at approval**; agreeing real targets is out of scope.
- [resolved] Other thresholds → assumption: stuck outbox `> 0` for 1 min (critical); oldest pending
  outbox row > 60 s for 2 min (critical); any dead letter in 5 min (warning); any dead-letter publish
  failure (critical); replication lag > 30 s for 2 min, matching `oms.query.max-replication-lag`
  (warning); leadership holders `!= 1` per role for 1 min (critical); oms-core series absent for
  2 min (critical).
- [resolved] Does "relay leadership" include the `SCHEDULER` role? → assumption: yes, one rule
  evaluated per role; both have the same exactly-one invariant (SPEC-0048).
- [resolved] Alerts for the other two services' dead letters? → assumption: yes, the dead-letter
  rule is per `service_name`, since all three export the same counter.
- [resolved] Dependency on sibling tickets → SPEC-0107 moves the Kafka error policy, including
  `DeadLetterMetrics`, into a shared library; this ticket assumes it keeps the metric names
  `kafka.dead.letters` / `kafka.dead.letters.failed` and their tags. SPEC-0099 (done before this one
  in the planned order) supplies the redrive admin API/UI the runbook annotations link to; if it is
  not done, the link points at the existing read-only admin endpoints instead. SPEC-0098 restricting
  actuator does not affect this: metrics reach Mimir over OTLP push, not scraping.
