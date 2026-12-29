---
type: Requirement
title: "Show system health on dashboards"
description: "Provisioned Grafana dashboards show the metrics of the services and the health of each part of the stack."
tags: [functional, dashboards, grafana, metrics, health]
status: stable
updated: "2026-12-28T23:31:22Z"
id: "FR-095"
priority: "should"
implementation: "implemented"
capability: "/capabilities/monitoring-and-alerting.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/metrics/OrderFlowMetrics.java"
  - resource: "repo:oms-core/grafana/dashboards/oms-overview.json"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/GrafanaDashboardsTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/DashboardMetricCoverageTest.java"
---
# Show system health on dashboards

Provisioned Grafana dashboards show the metrics of the services and the health of each part of the stack.

- **Given** a running stack with metrics export on,
- **when** an operator opens Grafana,
- **then** four provisioned dashboards show the OMS metrics and the health of the services and the infrastructure.

A test fails when a registered OMS metric is on no dashboard, unless it is excluded with a reason.

Capability: [monitoring-and-alerting](../monitoring-and-alerting.md).
