---
type: Requirement
title: "The live blotter keeps up"
description: "The live blotter shows every update within a second under load and stays responsive over a long session."
tags: [non-functional, performance, ui, streaming]
status: stable
updated: "2026-12-28T22:47:40Z"
id: "NFR-031"
priority: "should"
implementation: "partial"
capability: "/capabilities/admin-ui.md"
category: "performance"
metric: "Update lag p99, frame time p95, longest task, heap growth over a 10-minute run"
target: "1,000 ms, 50 ms, 250 ms, 10 % (budgets of the load harness)"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T22:47:40Z" }
sources:
  - resource: "repo:oms-ui/frontend/src/loadHarness/metrics.ts"
  - resource: "repo:oms-ui/frontend/src/loadHarness/LoadHarness.tsx"
  - resource: "repo:oms-ui/frontend/src/loadHarness/metrics.test.ts"
---
# NFR-031 The live blotter keeps up

The live blotter shows every update within a second under load and stays responsive over a long session.

| Category | Metric | Target |
|---|---|---|
| performance | Update lag p99, frame time p95, longest task, heap growth over a 10-minute run | 1,000 ms, 50 ms, 250 ms, 10 % (budgets of the load harness) |

## How it is met

The admin UI has a load harness, opened with `?loadHarness` in the URL after signing in. It feeds the blotter a synthetic
stream and compares the run with the budgets in `metrics.ts`. An update that was not applied fails the run. A run in a
hidden browser tab is not judged.

## How it is verified

`metrics.test.ts` proves that the harness computes and judges its figures correctly. The speed itself is measured by hand
in Chrome.

## Known gaps

- No automated test measures the speed, which is why the requirement is partial. A slower blotter is not noticed until
  somebody runs the harness.
- The stream is synthetic, so the network and the streaming service are not part of the measurement.

Capability: [Admin UI](../admin-ui.md).
