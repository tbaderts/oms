---
id: SPEC-0112
title: Scope the spec hook block to its own ticket
type: fix
status: done
awaiting:
autopilot: false
modules: [spec-tooling]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-06
blocked_from:
blocked_reason:
---

# SPEC-0112 — Scope the spec hook block to its own ticket

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

The spec hook's early-stage edit block (hookPreTool in spec.mjs) applies one autopilot ticket's pre-plan block to every module edit in the whole repository, so a session working another ticket in another module is blocked. Scope the block to the ticket's own modules, so parallel sessions on different tickets are not blocked by each other. From SPEC-0088 and SPEC-0089 follow-ups.

## Log

- 2026-12-06 created
- 2026-12-09 06:14 — proposal gate passed; awaiting human approval
- 2026-12-09 06:14 — proposal approved by Toni Badertscher
- 2026-12-09 06:14 — proposal → design
- 2026-12-09 06:18 — blocked: design ready for requester review
- 2026-12-09 07:01 — unblocked → design
- 2026-12-09 08:04 — autopilot on
- 2026-12-09 08:05 — design → plan
- 2026-12-09 08:05 — autopilot switched off: no progress after 2 continuation prompts at stage plan
- 2026-12-09 08:06 — plan → implement
- 2026-12-09 08:09 — verify run: pass
- 2026-12-09 08:11 — verify run: pass
- 2026-12-09 08:11 — implement → verify
- 2026-12-09 08:12 — verify → done
- 2026-12-25 08:16 — archived
