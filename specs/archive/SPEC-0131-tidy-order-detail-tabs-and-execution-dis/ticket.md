---
id: SPEC-0131
title: Tidy order detail tabs and execution display
type: fix
status: done
awaiting:
autopilot: false
modules: [oms-ui]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-15
blocked_from:
blocked_reason:
---

# SPEC-0131 — Tidy order detail tabs and execution display

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

a few small fixes for oms-ui:
- order of tabs in order detail screen: Details, Executions, History
- for Executions tab, have entries sorted by transact time, with newest on top
- for executions, display symbol (both execution blotter & order detail executions)

## Log

- 2026-12-15 created
- 2026-12-15 13:54 — autopilot on
- 2026-12-15 13:56 — set modules = oms-ui
- 2026-12-15 13:56 — proposal gate passed; awaiting human approval
- 2026-12-15 13:59 — proposal approved by Toni Badertscher
- 2026-12-15 13:59 — proposal → design
- 2026-12-15 14:00 — design → plan
- 2026-12-15 14:00 — blocked: Design ready for review (standing preference: hold after the design gate). Review design.md, then unblock to continue with the plan.
- 2026-12-15 14:00 — unblocked → plan
- 2026-12-15 14:00 — plan → implement
- 2026-12-15 14:05 — verify run: pass
- 2026-12-15 14:05 — implement → verify
- 2026-12-15 14:06 — verify → done
- 2026-12-15 14:06 — autopilot off
- 2026-12-25 08:56 — archived
