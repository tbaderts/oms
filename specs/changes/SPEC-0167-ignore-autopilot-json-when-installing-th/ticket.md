---
id: SPEC-0167
title: Ignore .autopilot.json when installing the engine
type: chore
status: design
awaiting:
autopilot: false
modules: [spec-tooling]
approvals: [proposal]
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
