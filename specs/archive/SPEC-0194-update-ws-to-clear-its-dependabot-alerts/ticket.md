---
id: SPEC-0194
title: Update ws to clear its Dependabot alerts
type: fix
status: done
awaiting:
autopilot: false
modules: [oms-ui, mission-control]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-30
blocked_from:
blocked_reason:
---

# SPEC-0194 — Update ws to clear its Dependabot alerts

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Create a spec ticket for the ws update: fix the 2 open Dependabot alerts of 2026-12-30 for ws (GHSA-w7p6-25gg-jppr, fixed in 8.23.2) in mission-control (installed 8.22.2) and oms-ui/frontend (installed 8.23.1), so that GitHub shows no open Dependabot alert for ws and the tests, lint, type checks and builds of both modules still pass.

## Log

- 2026-12-30 created
- 2026-12-30 22:26 — autopilot on (session 6eef8658)
- 2026-12-30 22:26 — proposal gate passed; awaiting human approval
- 2026-12-30 22:27 — proposal approved by Toni Badertscher
- 2026-12-30 22:27 — proposal → design
- 2026-12-30 22:27 — design gate passed; awaiting human approval
- 2026-12-30 22:27 — design approved by Toni Badertscher
- 2026-12-30 22:27 — design → plan
- 2026-12-30 22:27 — plan → implement
- 2026-12-30 22:29 — implement → verify
- 2026-12-30 22:51 — verify run: pass
- 2026-12-30 22:52 — verify → done
- 2026-12-30 22:52 — autopilot off
- 2026-12-31 07:38 — archived
