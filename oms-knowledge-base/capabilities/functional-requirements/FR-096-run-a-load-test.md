---
type: Requirement
title: "Run a load test"
description: "A developer can send orders at a set rate for a set time and keep the measured figures; a failed check beforehand sends nothing."
tags: [functional, load-test, performance, benchmark]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-096"
priority: "should"
implementation: "implemented"
capability: "/capabilities/load-testing.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:mission-control/src/server/run/RunEngine.ts"
  - resource: "repo:mission-control/src/server/run/LoadGenerator.ts"
  - resource: "repo:mission-control/test/server/RunEngine.test.ts"
  - resource: "repo:mission-control/test/server/LoadGenerator.test.ts"
  - resource: "repo:mission-control/test/server/Preflight.test.ts"
---
# Run a load test

A developer can send orders at a set rate for a set time and keep the measured figures; a failed check beforehand sends nothing.

- **Given** healthy targets on the allow list,
- **when** a developer starts a run,
- **then** orders are sent at the chosen rate and the figures of the run are stored; if a preflight check fails, no order is sent.

A run is limited to 200 orders per second and 600 seconds.

Capability: [load-testing](../load-testing.md).
