---
id: SPEC-0167
title: Ignore .autopilot.json when installing the engine
type: chore
status: done
awaiting:
autopilot: false
modules: [spec-tooling]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-19
blocked_from:
blocked_reason:
---

# SPEC-0167 — Ignore .autopilot.json when installing the engine

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

spec install should add specs/*/*/.autopilot.json to the target's .gitignore, or install --check should report its absence; both siblings have the line only by hand.

## Log

- 2026-12-19 created
- 2026-12-19 17:21 — proposal gate passed; awaiting human approval
- 2026-12-20 06:30 — proposal approved by Toni Badertscher
- 2026-12-20 06:30 — proposal → design
- 2026-12-26 18:22 — design gate passed; awaiting human approval
- 2026-12-26 18:28 — design approved by Toni Badertscher
- 2026-12-26 18:28 — design → plan
- 2026-12-26 18:40 — plan → implement
- 2026-12-26 18:42 — implement → verify
- 2026-12-26 18:56 — verify run: pass
- 2026-12-26 18:56 — verify → done
- 2026-12-26 19:04 — archived
