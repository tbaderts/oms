---
id: SPEC-0192
title: Fix the Dependabot alerts in the npm packages
type: chore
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

# SPEC-0192 — Fix the Dependabot alerts in the npm packages

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Create a spec ticket for the Dependabot alerts: fix the 14 open alerts of 2026-12-30 in oms-ui/frontend and mission-control (vite, vitest, @vitest/mocker, tinypool, hono and minimatch) by updating to versions without the reported vulnerabilities, so that GitHub shows no open Dependabot alert for these packages and the tests, lint, type checks and builds of both modules still pass.

## Log

- 2026-12-30 created
- 2026-12-30 18:36 — autopilot on (session 6eef8658)
- 2026-12-30 18:37 — proposal gate passed; awaiting human approval
- 2026-12-30 18:38 — proposal approved by Toni Badertscher
- 2026-12-30 18:38 — proposal → design
- 2026-12-30 18:43 — design gate passed; awaiting human approval
- 2026-12-30 20:22 — design approved by Toni Badertscher
- 2026-12-30 20:22 — design → plan
- 2026-12-30 20:23 — plan → implement
- 2026-12-30 20:29 — implement → verify
- 2026-12-30 21:01 — verify run: fail
- 2026-12-30 21:22 — verify run: pass
- 2026-12-30 21:23 — verify → done
- 2026-12-30 21:23 — autopilot off
- 2026-12-30 21:41 — archived
