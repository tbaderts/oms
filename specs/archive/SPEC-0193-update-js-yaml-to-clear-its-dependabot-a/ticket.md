---
id: SPEC-0193
title: Update js-yaml to clear its Dependabot alerts
type: fix
status: done
awaiting:
autopilot: false
modules: [oms-ui, oms-knowledge-base, spec-tooling]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-30
blocked_from:
blocked_reason:
---

# SPEC-0193 — Update js-yaml to clear its Dependabot alerts

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Create a spec ticket for the js-yaml update: fix the 2 open Dependabot alerts of 2026-12-30 for js-yaml (GHSA-2xrw-5p2q-h55j, installed 4.3.2, fixed in 4.3.3) in oms-ui/frontend and tools/okf-check, so that GitHub shows no open Dependabot alert for js-yaml and the tests and checks of both still pass.

## Log

- 2026-12-30 created
- 2026-12-30 21:43 — autopilot on (session 6eef8658)
- 2026-12-30 21:43 — set modules = oms-ui, oms-knowledge-base, spec-tooling
- 2026-12-30 21:43 — proposal gate passed; awaiting human approval
- 2026-12-30 21:44 — proposal approved by Toni Badertscher
- 2026-12-30 21:44 — proposal → design
- 2026-12-30 21:45 — design gate passed; awaiting human approval
- 2026-12-30 21:58 — design approved by Toni Badertscher
- 2026-12-30 21:58 — design → plan
- 2026-12-30 21:58 — plan → implement
- 2026-12-30 22:03 — implement → verify
- 2026-12-30 22:13 — verify run: pass
- 2026-12-30 22:13 — verify → done
- 2026-12-30 22:13 — autopilot off
- 2026-12-30 22:26 — archived
