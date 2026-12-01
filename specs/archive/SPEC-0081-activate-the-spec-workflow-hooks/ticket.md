---
id: SPEC-0081
title: Activate the spec workflow hooks
type: chore
status: done
awaiting:
autopilot: false
modules: [oms-knowledge-base]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-11-29
blocked_from:
blocked_reason:
---

# SPEC-0081 — Activate the spec workflow hooks

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Activate spec hooks: merge specs/tools/settings-hooks.json into .claude/settings.json so the PreToolUse/Stop guardrails actually run.

## Log

- 2026-11-29 created
- 2026-11-29 07:31 — autopilot on
- 2026-11-29 07:33 — set modules = oms-knowledge-base
- 2026-11-29 07:33 — proposal gate passed; awaiting human approval
- 2026-11-29 07:35 — proposal approved by Toni Badertscher
- 2026-11-29 07:35 — proposal → design
- 2026-11-29 07:36 — design → plan
- 2026-11-29 07:37 — plan → implement
- 2026-11-29 07:38 — verify run: pass
- 2026-11-29 07:38 — implement → verify
- 2026-11-29 07:40 — verify run: pass
- 2026-11-29 07:40 — autopilot switched off: no progress after 2 continuation prompts at stage verify
- 2026-11-29 07:42 — verify run: pass
- 2026-11-29 07:42 — verify → done
- 2026-11-29 07:42 — autopilot off
- 2026-12-01 06:11 — archived
