---
type: Requirement
title: "Alert an operator"
description: "An alert fires when a signal crosses its threshold, names a runbook and is routed to the contact point of the operators."
tags: [functional, alerts, notification, on-call, runbook]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-094"
priority: "must"
implementation: "implemented"
capability: "/capabilities/monitoring-and-alerting.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:oms-core/grafana/provisioning/alerting/oms-rules.yml"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/leadership/LeadershipMetrics.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/AlertRuleEvaluationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/AlertRulesProvisioningTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/AlertingProvisioningContainerTest.java"
---
# Alert an operator

An alert fires when a signal crosses its threshold, names a runbook and is routed to the contact point of the operators.

- **Given** a signal that crosses the threshold of its alert rule,
- **when** Grafana evaluates the rule,
- **then** the alert fires with a link to its runbook and is routed to the `oms-webhook` contact point.

Tests prove that each rule fires and that Grafana loads the routing. No test delivers a real notification. The rules are in [Observability](../../infrastructure/observability.md#alerts).

Capability: [monitoring-and-alerting](../monitoring-and-alerting.md).
