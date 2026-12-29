---
type: Use Case
title: "Respond to an alert"
description: "An alert tells an operator that something needs attention, and its runbook leads to the cause."
tags: [use-case, on-call, incident, runbook]
status: stable
updated: "2026-12-28T23:02:13Z"
id: "UC-028"
actors: [/capabilities/actors/operations-user.md]
capability: "/capabilities/monitoring-and-alerting.md"
---
# UC-028 Respond to an alert

An alert tells an operator that something needs attention, and its runbook leads to the cause.

Capability: [monitoring-and-alerting](../monitoring-and-alerting.md). Actors: [Operations User](../actors/operations-user.md).

## Preconditions

- Telemetry export is on, and the contact point is configured.

## Main Flow

1. A signal crosses its threshold and Grafana sends the alert to the contact point.
2. The operator opens the runbook that the alert links to.
3. The operator looks at the dashboards, logs and traces of the service.
4. The operator removes the cause, and the alert resolves by itself.

## Alternative Flows

- The cause is a stuck message or a dead letter: go on with UC-024.
- oms-core sends no metrics at all: the rule on absent metrics fires.

## Postconditions

- The system works again and the alert is resolved.

## Requirements

- [FR-094 Alert an operator](../functional-requirements/FR-094-alert-an-operator.md)
- [FR-095 Show system health on dashboards](../functional-requirements/FR-095-show-system-health-on-dashboards.md)
- [NFR-007 Observable command processing](../non-functional-requirements/NFR-007-observability.md)
- [NFR-028 Every metric is visible and every alert works](../non-functional-requirements/NFR-028-every-metric-is-visible-and-every-alert-works.md)
- [NFR-032 A lost instance does not stop the service](../non-functional-requirements/NFR-032-a-lost-instance-does-not-stop-the-service.md)
