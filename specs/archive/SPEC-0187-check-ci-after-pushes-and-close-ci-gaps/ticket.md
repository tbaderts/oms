---
id: SPEC-0187
title: Check CI after pushes and close CI gaps
type: chore
status: done
awaiting:
autopilot: false
modules: [spec-tooling, oms-knowledge-base, oms-ui]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-30
blocked_from:
blocked_reason:
---

# SPEC-0187 — Check CI after pushes and close CI gaps

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Create the spec ticket for the CI check after each push and the missing CI checks: after each push, Claude watches the CI run and fixes failures before the next ticket, and at session start it checks the last nightly; build.yml runs the checks that today only spec verify runs locally (the oms-ui lint and the missing knowledge base checks).

## Log

- 2026-12-30 created
- 2026-12-30 11:33 — autopilot on (session 6eef8658)
- 2026-12-30 11:34 — set modules = spec-tooling, oms-knowledge-base
- 2026-12-30 11:34 — proposal gate passed; awaiting human approval
- 2026-12-30 11:38 — proposal approved by Toni Badertscher
- 2026-12-30 11:38 — proposal → design
- 2026-12-30 11:39 — design gate passed; awaiting human approval
- 2026-12-30 11:40 — design approved by Toni Badertscher
- 2026-12-30 11:40 — design → plan
- 2026-12-30 11:40 — plan → implement
- 2026-12-30 11:43 — autopilot off
- 2026-12-30 11:43 — autopilot on (session 6eef8658)
- 2026-12-30 11:43 — autopilot on (session 6eef8658)
- 2026-12-30 11:44 — implement → verify
- 2026-12-30 12:32 — autopilot off
- 2026-12-30 12:33 — autopilot on (session 6eef8658)
- 2026-12-30 12:33 — set modules = spec-tooling, oms-knowledge-base, oms-ui
- 2026-12-30 12:37 — verify run: pass
- 2026-12-30 12:37 — autopilot switched off: no progress after 2 continuation prompts at stage verify
- 2026-12-30 17:15 — verify run: pass
- 2026-12-30 17:15 — verify → done
- 2026-12-30 20:25 — archived
