---
id: SPEC-0165
title: Tighten the spec hooks' command and file matching
type: fix
status: done
awaiting:
autopilot: false
modules: [spec-tooling, oms-knowledge-base]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-19
blocked_from:
blocked_reason:
---

# SPEC-0165 — Tighten the spec hooks' command and file matching

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

The hooks match human-only commands and the autopilot claim anywhere in a shell line, which leaves a window for quoted text; match them strictly. Match the process rules for ticket.md, evidence/ and .autopilot.json case-insensitively. Cover spec request-changes in check-hooks through the registered hook command, and name it next to spec approve in CLAUDE.md's never-run rule.

## Log

- 2026-12-19 created
- 2026-12-19 17:21 — proposal gate passed; awaiting human approval
- 2026-12-20 06:30 — proposal approved by Toni Badertscher
- 2026-12-20 06:30 — proposal → design
- 2026-12-26 18:22 — design gate passed; awaiting human approval
- 2026-12-26 18:28 — design approved by Toni Badertscher
- 2026-12-26 18:28 — design → plan
- 2026-12-27 07:37 — plan → implement
- 2026-12-27 07:50 — implement → verify
- 2026-12-27 09:05 — verify run: pass
- 2026-12-27 09:05 — verify → done
- 2026-12-27 10:18 — archived
