---
type: Requirement
title: "Sustained throughput"
description: "The stack sustains the target rate of orders and executions without a growing backlog."
tags: [non-functional, performance, throughput, load-test]
status: draft
updated: "2026-12-28T22:47:40Z"
id: "NFR-017"
priority: "should"
implementation: "not-implemented"
capability: "/capabilities/load-testing.md"
category: "performance"
metric: "Orders and executions per second sustained without a growing outbox or consumer backlog"
target: "200 orders/s and 1,000 executions/s (target of SPEC-0144)"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T22:47:40Z" }
sources:
  - resource: "repo:mission-control/src/server/run/RunEngine.ts"
  - resource: "repo:mission-control/src/server/run/StackFigures.ts"
  - resource: "repo:mission-control/test/server/RunEngine.test.ts"
---
# NFR-017 Sustained throughput

The stack sustains the target rate of orders and executions without a growing backlog.

| Category | Metric | Target |
|---|---|---|
| performance | Orders and executions per second sustained without a growing outbox or consumer backlog | 200 orders/s and 1,000 executions/s (target of SPEC-0144) |

## What exists today

The means to measure it exist, the proof does not. Mission Control sends orders at a set rate, over many accounts and to
several oms-core instances, and stores the figures of the stack with the run.

## How it is verified

No run at the target rate has been made. The tests of Mission Control prove the tool, not the rate.

The recorded baseline of 2026-12-08 is a median of 187 commands per second, on one instance with one account and one fill
per order. That is another load shape, so it neither proves nor disproves the target
([Performance Measurements](../../architecture/performance-measurements.md)).

## Known gaps

- The load test is blocked until a larger machine is available (SPEC-0144).

Capability: [Load Runs and Latency Investigation](../load-testing.md).
