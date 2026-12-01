---
id: SPEC-0082
title: Deepen oms-core OpenTelemetry instrumentation and dashboards
type: feature
status: done
awaiting:
autopilot: false
modules: [oms-core, oms-knowledge-base]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-11-29
blocked_from:
blocked_reason:
---

# SPEC-0082 — Deepen oms-core OpenTelemetry instrumentation and dashboards

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

I want to have detailed instrumentation (i.e. open telemetry for grafana lgtm) of oms internal processing like pipelines, performance metrics, errors/bottelnecks etc. analyze what's there already, improve my end-to-end visibility of it including improving or building better grafana dashboards. we will focus on oms-core first, but probably want to have all oms services covered eventually. we use grafana, there is a mcp server for that as well, not sure if it's configured and what state it's in.

## Log

- 2026-11-29 created
- 2026-11-29 07:44 — autopilot on
- 2026-11-29 07:47 — proposal gate passed; awaiting human approval
- 2026-11-29 07:54 — proposal approved by Toni Badertscher
- 2026-11-29 07:54 — proposal → design
- 2026-11-29 07:56 — autopilot switched off: no progress after 2 continuation prompts at stage design
- 2026-11-29 07:56 — reopened at proposal: Analysis error found at design: Kafka consumer/producer spans DO reach Tempo (trace ca293e07... shows them); my earlier TraceQL searches went through the grafana MCP search_tempo_traces tool, which returns nothing even when Tempo/Grafana search works. The real gap is below the entry spans: the HTTP command span and Kafka consumer spans have no child spans (processor, pipeline, task, DB, outbox). Why, What Changes, Scope and AC-1 corrected; AC-1 now covers both entry points (HTTP and Kafka).
- 2026-11-29 07:57 — proposal gate passed; awaiting human approval
- 2026-11-29 07:57 — proposal approved by Toni Badertscher
- 2026-11-29 07:57 — proposal → design
- 2026-11-29 07:57 — autopilot on
- 2026-11-29 08:02 — design → plan
- 2026-11-29 08:03 — plan → implement
- 2026-11-29 10:34 — verify run: pass
- 2026-11-29 10:35 — verify run: pass
- 2026-11-29 10:35 — implement → verify
- 2026-11-29 10:48 — reopened at implement: spec-reviewer findings: (2, major) AC-2 'remaining spans close' assertion is a tautology since only ended spans are exported; (1, blocking) AC-1 test strengthened after last verify, evidence stale; minor: GrafanaDashboardsTest omits oms-pipeline.json, panel check counts 'or on() vector(0)' fallbacks as data, live AC-5 check doesn't require a producer span, AC-4 bounds undocumented, stray hs_err/replay JVM crash logs.
- 2026-11-29 13:25 — implement → verify
- 2026-11-29 13:31 — autopilot switched off: no progress after 2 continuation prompts at stage verify
- 2026-11-29 13:37 — verify run: pass
- 2026-11-29 13:37 — verify → done
- 2026-11-29 13:37 — autopilot off
- 2026-12-01 06:11 — archived
