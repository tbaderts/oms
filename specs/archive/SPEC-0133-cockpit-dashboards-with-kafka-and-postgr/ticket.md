---
id: SPEC-0133
title: Cockpit dashboards with Kafka and Postgres coverage
type: feature
status: done
awaiting:
autopilot: false
modules: [oms-core, oms-knowledge-base]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-16
blocked_from:
blocked_reason:
---

# SPEC-0133 — Cockpit dashboards with Kafka and Postgres coverage

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

improve grafana dashboards:
- I would like to have a cockpit style view of services and service health (in the overview dashboard)
- make sure we cover all features and metrics of oms
- I'm not sure we cover all kafka metrics, in particular consumer lag
- need to have some postgres coverage, same for replica and monitor replication lag

## Log

- 2026-12-16 created
- 2026-12-16 13:41 — autopilot on
- 2026-12-16 13:42 — proposal gate passed; awaiting human approval
- 2026-12-16 13:47 — proposal approved by Toni Badertscher
- 2026-12-16 13:47 — proposal → design
- 2026-12-16 13:50 — design → plan
- 2026-12-16 13:50 — blocked: Design ready for review (design.md): Alloy built-in Kafka/Postgres exporters + remote_write, process_uptime-freshness health tiles, new OMS Infrastructure dashboard, slot-based replication lag, source-scan metric coverage test, two new alerts. Unblock to continue with the plan.
- 2026-12-16 14:38 — unblocked → plan
- 2026-12-16 14:39 — plan → implement
- 2026-12-16 15:06 — autopilot switched off: no progress after 2 continuation prompts at stage implement
- 2026-12-16 15:06 — blocked: Docker is not running (Docker Desktop engine pipe missing, probably after a restart). Done without it: T-1..T-7, T-11; T-9/T-10 scripts written. Still need Docker: T-8 verify (alert tests use Testcontainers/promtool; the session ended mid-run), T-9/T-10 live runs on the compose stack, T-12 ./gradlew check, T-13 verify. Unblock once Docker Desktop and the compose stack are up (docker compose up -d).
- 2026-12-16 15:14 — unblocked → implement
- 2026-12-16 15:14 — autopilot on
- 2026-12-16 16:10 — verify run: pass
- 2026-12-16 16:10 — implement → verify
- 2026-12-16 16:11 — autopilot switched off: no progress after 2 continuation prompts at stage verify
- 2026-12-16 16:14 — reopened at implement: Review finding 1 (major, confirmed): oms-core test/integrationTest tasks do not declare grafana/ or the sibling module sources as inputs, so DashboardMetricCoverageTest (AC-6) and the SourceMeters-based checks can stay UP-TO-DATE after a dashboard or meter change.
- 2026-12-16 16:27 — implement → verify
- 2026-12-17 05:40 — autopilot on
- 2026-12-17 05:46 — autopilot switched off: no progress after 2 continuation prompts at stage verify
- 2026-12-17 05:54 — verify run: pass
- 2026-12-17 05:55 — verify → done
- 2026-12-17 05:55 — autopilot off
- 2026-12-25 08:56 — archived
