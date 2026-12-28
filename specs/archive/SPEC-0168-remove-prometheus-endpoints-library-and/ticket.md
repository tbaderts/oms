---
id: SPEC-0168
title: Remove Prometheus endpoints, library and test image
type: refactor
status: done
awaiting:
autopilot: false
modules: [oms-core, oms-streaming-service, oms-exchange-simulator, oms-price-service, oms-ui, oms-knowledge-base]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-25
blocked_from:
blocked_reason:
---

# SPEC-0168 — Remove Prometheus endpoints, library and test image

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

remove all the prometheus stuff from everywhere, including developer-cockpit monitoring tab

## Log

- 2026-12-25 created
- 2026-12-25 13:01 — set modules = oms-core, oms-streaming-service, oms-exchange-simulator, oms-price-service, oms-ui, oms-knowledge-base
- 2026-12-25 13:01 — proposal gate passed; awaiting human approval
- 2026-12-25 13:05 — proposal approved by Toni Badertscher
- 2026-12-25 13:05 — proposal → design
- 2026-12-26 18:19 — design gate passed; awaiting human approval
- 2026-12-26 18:28 — design approved by Toni Badertscher
- 2026-12-26 18:28 — design → plan
- 2026-12-26 18:38 — plan → implement
- 2026-12-27 07:53 — implement → verify
- 2026-12-27 08:56 — verify run: fail
- 2026-12-27 14:32 — verify run: fail
- 2026-12-27 14:37 — verify run: pass
- 2026-12-27 14:37 — verify → done
- 2026-12-27 14:38 — archived
