---
type: Requirement
title: "Every metric is visible and every alert works"
description: "Each metric that a service registers is on a dashboard, and each alert rule queries a known metric, fires at its threshold and has a runbook."
tags: [non-functional, observability, metrics, alerting, grafana]
status: stable
updated: "2026-12-28T23:25:34Z"
id: "NFR-028"
priority: "should"
implementation: "implemented"
capability: "/capabilities/monitoring-and-alerting.md"
category: "observability"
metric: "Metrics on no dashboard; alert rules with an unknown metric, a wrong threshold or no runbook"
target: "0; 0"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T22:47:40Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/metrics/OrderFlowMetrics.java"
  - resource: "repo:oms-core/grafana/provisioning/alerting/oms-rules.yml"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/DashboardMetricCoverageTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/AlertRulesProvisioningTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/AlertRuleEvaluationTest.java"
---
# NFR-028 Every metric is visible and every alert works

Each metric that a service registers is on a dashboard, and each alert rule queries a known metric, fires at its threshold and has a runbook.

| Category | Metric | Target |
|---|---|---|
| observability | Metrics on no dashboard; alert rules with an unknown metric, a wrong threshold or no runbook | 0; 0 |

## How it is met

Dashboards, alert rules and their routing are files in `oms-core/grafana`, provisioned read-only. The tests compare them
with the metrics in the code. A metric on no dashboard fails `./gradlew buildAll`. The two alert rule tests need Docker,
so a rule that is not covered fails only `./gradlew checkAll`. What the dashboards and rules show:
[Observability](../../infrastructure/observability.md).

## How it is verified

- `DashboardMetricCoverageTest` reads the metric names from the sources of the services and names each one that no
  dashboard queries. An exclusion needs a reason; there is none today.
- `AlertRulesProvisioningTest`: known metrics, routing to the contact point, an existing panel and a runbook heading for
  every rule.
- `AlertRuleEvaluationTest`: each rule fires on synthetic series in Mimir. All but `oms_end_of_day_failures` also have a
  case in which they stay quiet.

## Known gaps

- Delivery of a notification to a real receiver is not tested. Compose sends it to the local `alert-sink`.

Capability: [System Monitoring and Alerting](../monitoring-and-alerting.md).
