---
id: SPEC-0115
title: Update deprecated CI actions and vitest config
type: chore
status: done
awaiting:
autopilot: false
modules: [spec-tooling, mission-control, oms-knowledge-base]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-06
blocked_from:
blocked_reason:
---

# SPEC-0115 — Update deprecated CI actions and vitest config

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

GitHub flags the build workflow's actions as deprecated (setup-java@v4, and checkout, setup-node, upload-artifact and setup-gradle running on Node 20), and mission-control's vitest config uses the deprecated environmentMatchGlobs. Move to the current major versions and to test.projects, with the build workflow still green on push. From SPEC-0096 follow-ups.

## Log

- 2026-12-06 created
- 2026-12-09 06:14 — proposal gate passed; awaiting human approval
- 2026-12-09 06:14 — proposal approved by Toni Badertscher
- 2026-12-09 06:14 — proposal → design
- 2026-12-09 06:18 — blocked: design ready for requester review
- 2026-12-09 09:57 — unblocked → design
- 2026-12-09 09:57 — design → plan
- 2026-12-09 09:58 — plan → implement
- 2026-12-09 09:58 — set modules = spec-tooling, mission-control, oms-knowledge-base
- 2026-12-09 11:46 — verify run: pass
- 2026-12-09 11:50 — verify run: pass
- 2026-12-09 12:31 — implement → verify
- 2026-12-09 12:32 — verify run: pass
- 2026-12-09 12:32 — verify → done
- 2026-12-25 08:17 — archived
