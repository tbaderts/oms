---
type: Requirement
title: "Rebuild a projection from the event log"
description: "An operator can recompute a projection from the order events; nothing is published, and a failed rebuild changes nothing."
tags: [functional, operations, projection, rebuild, repair]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-069"
priority: "should"
implementation: "implemented"
capability: "/capabilities/failure-recovery.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/projection/ProjectionRebuilder.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/projection/ProjectionsEndpoint.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ProjectionRebuildIntegrationTest.java"
---
# Rebuild a projection from the event log

An operator can recompute a projection from the order events; nothing is published, and a failed rebuild changes nothing.

- **Given** a projection that must be recomputed,
- **when** an operator calls `POST /actuator/projections/{name}/rebuild`,
- **then** its rows are reproduced from the events without publishing a message, and if a fill event has no matching execution the view stays as it was.

The rebuild needs the role `oms-ops`. It locks the projection table, so fills wait or are retried meanwhile (TD-19).

Capability: [failure-recovery](../failure-recovery.md).
