---
id: SPEC-0180
title: Rename the org.example packages to org.omslab
type: refactor
status: done
awaiting:
autopilot: false
modules: [oms-contracts, oms-kafka-errors, oms-core, oms-streaming-service, oms-exchange-simulator, oms-price-service, oms-ui, oms-knowledge-base, spec-tooling, mission-control]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-28
blocked_from:
blocked_reason:
---

# SPEC-0180 — Rename the org.example packages to org.omslab

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

when we started building oms and related services/projects, we didn't think about branding or naming. packaes are under org.example for most of it and I would like to switch it to something more explicit, showings it's intent & purpose. it's an open source oms project embracing AI augmented development, a platform to experiment with wath's possible with frontier AI. maybe we also come up with a project name a logo. [Later, after comparing names and logo options:] go with omslab, draft both tickets, no data to keep

## Log

- 2026-12-28 created
- 2026-12-28 08:42 — proposal gate passed; awaiting human approval
- 2026-12-28 09:26 — proposal approved by Toni Badertscher
- 2026-12-28 09:26 — proposal → design
- 2026-12-28 11:05 — design gate passed; awaiting human approval (policy exceptions: P-04)
- 2026-12-28 11:32 — design approved by Toni Badertscher
- 2026-12-28 11:32 — design → plan
- 2026-12-28 11:42 — plan → implement
- 2026-12-28 12:14 — implement → verify
- 2026-12-28 13:27 — verify run: pass
- 2026-12-28 13:51 — verify → done
- 2026-12-28 17:16 — archived
