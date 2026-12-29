---
type: Requirement
title: "Investigate a run with an AI agent"
description: "An AI agent can look into the latency of a stored run by querying telemetry, in a limited number of steps."
tags: [functional, load-test, latency, ai-agent, analysis]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-097"
priority: "could"
implementation: "implemented"
capability: "/capabilities/load-testing.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:mission-control/src/server/ai/InvestigationService.ts"
  - resource: "repo:mission-control/test/server/InvestigationService.test.ts"
  - resource: "repo:mission-control/test/server/api.test.ts"
---
# Investigate a run with an AI agent

An AI agent can look into the latency of a stored run by querying telemetry, in a limited number of steps.

- **Given** a stored run,
- **when** a developer starts an investigation,
- **then** the agent queries the telemetry tools in a bounded number of steps and streams its answer.

The default is 8 steps and the most is 20.

Capability: [load-testing](../load-testing.md).
