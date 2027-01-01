---
id: SPEC-0197
title: Add a cross-service scenario suite to mission-control
type: feature
status: blocked
awaiting:
autopilot: true
modules: [mission-control, oms-knowledge-base]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-31
blocked_from: implement
blocked_reason: T-7, T-8, T-9 and T-11 need live runs on the compose stack, and its Docker VM is out of memory: 180 MB of 4.7 GB available, swap full, memory pressure 92 %, a Keycloak token takes 5 to 10 s, docker ps times out. Tried: three starts of the suite; its first check refused each because of Keycloak, and no command was sent. Everything else is implemented and green. Needed: the maintainer frees memory in the VM, for example by stopping grafana, loki, tempo, mimir, alloy, alert-sink, kafka-exporter, oms-ui, oms-query, oms-streaming-service and postgres-replica, which the suite does not need, or allows the agent to stop them. oms-core must be healthy and must not be in use by another session.
---

# SPEC-0197 — Add a cross-service scenario suite to mission-control

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

The maintainer is considering 'moving some testing related features from developer-cockpit to mission-control and have more integration test capabilities added there'. Following the review: add scenarios to mission-control that send commands to the running stack and check the order states, events and executions, run with one command and a non-zero exit on failure. The API Explorer stays in the developer cockpit as the manual console. Fault injection, the simulator control API and the stack verify module come in later tickets.

## Log

- 2026-12-31 created
- 2026-12-31 12:40 — proposal gate passed; awaiting human approval
- 2026-12-31 13:02 — proposal approved by Toni Badertscher
- 2026-12-31 13:02 — proposal → design
- 2026-12-31 14:38 — autopilot on (session 54b92a6f)
- 2026-12-31 14:43 — design gate passed; awaiting human approval
- 2026-12-31 14:53 — design approved by Toni Badertscher
- 2026-12-31 14:53 — design → plan
- 2026-12-31 14:54 — plan → implement
- 2026-12-31 15:10 — blocked: T-7, T-8, T-9 and T-11 need live runs on the compose stack, and its Docker VM is out of memory: 180 MB of 4.7 GB available, swap full, memory pressure 92 %, a Keycloak token takes 5 to 10 s, docker ps times out. Tried: three starts of the suite; its first check refused each because of Keycloak, and no command was sent. Everything else is implemented and green. Needed: the maintainer frees memory in the VM, for example by stopping grafana, loki, tempo, mimir, alloy, alert-sink, kafka-exporter, oms-ui, oms-query, oms-streaming-service and postgres-replica, which the suite does not need, or allows the agent to stop them. oms-core must be healthy and must not be in use by another session.
