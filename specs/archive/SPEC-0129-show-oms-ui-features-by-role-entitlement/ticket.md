---
id: SPEC-0129
title: Show oms-ui features by role entitlements
type: feature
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

# SPEC-0129 — Show oms-ui features by role entitlements

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

I want to make features available in oms-ui entitlements based. currently, the trader role sees outbox and dead letter fetures in ui, but when trying to use it, he gets a 403 request failed back. it would be better to only display the features that the role is entitled for. similarly, the ops role should not be able to see the order entry screen.

## Log

- 2026-12-15 created
- 2026-12-15 05:14 — autopilot on
- 2026-12-15 05:15 — set modules = oms-ui, oms-knowledge-base
- 2026-12-15 05:15 — proposal gate passed; awaiting human approval
- 2026-12-15 05:19 — proposal approved by Toni Badertscher
- 2026-12-15 05:19 — proposal → design
- 2026-12-15 05:20 — design → plan
- 2026-12-15 05:20 — blocked: Design passed its gate; held for the requester to review design.md before planning (standing preference). Unblock to continue with plan and implementation.
- 2026-12-15 05:31 — unblocked → plan
- 2026-12-15 05:31 — plan → implement
- 2026-12-15 05:38 — verify run: pass
- 2026-12-15 05:38 — implement → verify
- 2026-12-15 05:39 — autopilot switched off: no progress after 2 continuation prompts at stage verify
- 2026-12-15 05:41 — verify run: pass
- 2026-12-15 05:41 — verify → done
- 2026-12-15 05:41 — autopilot off
- 2026-12-25 08:56 — archived
