---
type: Capability
title: "System Monitoring and Alerting"
description: "Dashboards, health checks and alerts with runbooks that tell an operator when the OMS needs attention."
tags: [monitoring, alerts, dashboards, health, on-call, runbook, grafana, metrics, logs, traces]
status: stable
updated: "2026-12-28T23:02:15Z"
maturity: "implemented"
commands: []
features: []
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:15Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/metrics/OrderFlowMetrics.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/leadership/LeadershipHealthIndicator.java"
  - resource: "repo:oms-core/grafana/provisioning/alerting/oms-rules.yml"
  - resource: "repo:oms-core/grafana/dashboards/oms-overview.json"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/AlertRuleEvaluationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/AlertRulesProvisioningTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/GrafanaDashboardsTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/DashboardMetricCoverageTest.java"
---
# System Monitoring and Alerting

The services export metrics, logs and traces. Grafana shows them and alerts when something needs a person.

## What an operator can look at

- **Four dashboards:** OMS Overview, OMS Services, OMS Pipeline and OMS Infrastructure
  ([contents](../infrastructure/observability.md#dashboards)).
- **Logs and traces** of the services ([Logging and Tracing](../architecture/patterns/logging-and-tracing.md)).
- **Health** of each service, and which instance leads the relay and the scheduled jobs.

## What raises an alert

22 [alert rules](../infrastructure/observability.md#alerts) watch the messages, the commands, the scheduled jobs,
the platform and the latency of orders. Each alert has a
[runbook](../infrastructure/observability.md#runbooks) that says what to do.

## Actors and use cases of system monitoring and alerting

- [UC-028 Respond to an alert](use-cases/UC-028-respond-to-an-alert.md): [Operations User](actors/operations-user.md)

## Requirements of system monitoring and alerting

- [FR-094 Alert an operator](functional-requirements/FR-094-alert-an-operator.md)
- [FR-095 Show system health on dashboards](functional-requirements/FR-095-show-system-health-on-dashboards.md)
- [NFR-007 Observable command processing](non-functional-requirements/NFR-007-observability.md)
- [NFR-028 Every metric is visible and every alert works](non-functional-requirements/NFR-028-every-metric-is-visible-and-every-alert-works.md)

## Interfaces and details of system monitoring and alerting

- [Observability](../infrastructure/observability.md): signals, dashboards, alert rules and runbooks
- [Order SLA Monitoring](order-sla-monitoring.md): the latency of orders

## Known gaps of system monitoring and alerting

- No test delivers a notification to a real contact point.
- No alert watches the number of held order trees.
