---
id: SPEC-0127
title: Render stacked dialogs through a portal
type: refactor
status: done
awaiting:
autopilot: false
modules: [oms-ui, oms-knowledge-base]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-15
blocked_from:
blocked_reason:
---

# SPEC-0127 — Render stacked dialogs through a portal

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Follow-up from SPEC-0125: the execution detail dialog opened from an order's Executions tab is rendered inside the order dialog's DOM, not through a portal. It works today, but a future transform, filter or contain on .detail-modal would trap the overlay inside the order dialog. Render stacked dialogs so their visual stacking cannot be broken by the parent dialog's styles, and prove it.

## Log

- 2026-12-15 created
- 2026-12-15 06:26 — autopilot on
- 2026-12-15 06:27 — proposal gate passed; awaiting human approval
- 2026-12-15 06:52 — proposal approved by Toni Badertscher
- 2026-12-15 06:52 — proposal → design
- 2026-12-15 06:53 — design → plan
- 2026-12-15 06:53 — blocked: Design passed its gate; held for the requester to review design.md before planning (standing preference). Unblock to continue with plan and implementation.
- 2026-12-15 06:54 — unblocked → plan
- 2026-12-15 06:54 — set modules = oms-ui, oms-knowledge-base
- 2026-12-15 06:54 — plan → implement
- 2026-12-15 06:57 — verify run: pass
- 2026-12-15 06:57 — implement → verify
- 2026-12-15 06:58 — autopilot switched off: no progress after 2 continuation prompts at stage verify
- 2026-12-15 07:01 — verify run: pass
- 2026-12-15 07:01 — verify → done
- 2026-12-15 07:01 — autopilot off
- 2026-12-25 08:56 — archived
