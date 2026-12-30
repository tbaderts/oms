---
type: Capability
title: "Load Runs and Latency Investigation"
description: "Sending a controlled load of orders, recording how long each step took, and asking an AI agent why it was slow (Mission Control)."
tags: [load-test, performance, benchmark, latency, mission-control, ai-agent, throughput]
status: stable
updated: "2026-12-29T00:37:16Z"
maturity: "implemented"
commands: []
features: ["http:/mc/runs", "http:/mc/runs/:id", "http:/mc/runs/:id/stop", "http:/mc/runs/:id/samples", "http:/mc/runs/:id/stream", "http:/mc/ai/status", "http:/mc/runs/:id/investigate", "http:/mc/investigations/:invId/stop"]
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:15Z" }
sources:
  - resource: "repo:mission-control/src/server/run/RunEngine.ts"
  - resource: "repo:mission-control/src/server/run/LoadGenerator.ts"
  - resource: "repo:mission-control/src/server/ai/InvestigationService.ts"
  - resource: "repo:mission-control/test/server/RunEngine.test.ts"
  - resource: "repo:mission-control/test/server/Preflight.test.ts"
  - resource: "repo:mission-control/test/server/InvestigationService.test.ts"
relations:
  dependsOn: [/tools/mission-control.md, /capabilities/exchange-simulation.md]
---
# Load Runs and Latency Investigation

Mission Control is a local tool for developers. It sends orders at a steady rate, follows each one until it is
done, and shows the figures.

## How a load run works

A developer chooses the rate, the duration and the kind of order. The tool first checks that the target may be
used and that the services answer. Then it sends the orders and measures how long each step of each order took.
Finished runs are stored and can be opened again.

## How a run is investigated

A developer asks a question about a stored run. An AI agent then looks into the telemetry and the slow orders
of the run, and answers. It needs a key of a model provider, or the address of a local model; without one only
the investigation is off.

## Actors and use cases of load runs and latency investigation

- [UC-029 Run a load test and investigate it](use-cases/UC-029-run-a-load-test-and-investigate-it.md): [Developer](actors/developer.md), [AI Agent](actors/ai-agent.md)

## Requirements of load runs and latency investigation

- [FR-096 Run a load test](functional-requirements/FR-096-run-a-load-test.md)
- [FR-097 Investigate a run with an AI agent](functional-requirements/FR-097-investigate-a-run-with-an-ai-agent.md)
- [NFR-017 Sustained throughput](non-functional-requirements/NFR-017-sustained-throughput.md)

## Interfaces and details of load runs and latency investigation

- [Mission Control](../tools/mission-control.md): phases, figures and settings
- [Performance Measurements](../architecture/performance-measurements.md): results so far

## Known gaps of load runs and latency investigation

- The target load of 200 orders and 1,000 executions per second is not proven (TD-27).
