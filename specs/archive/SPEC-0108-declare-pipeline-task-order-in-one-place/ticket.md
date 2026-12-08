---
id: SPEC-0108
title: Declare pipeline task order in one place
type: refactor
status: done
awaiting:
autopilot: false
modules: [oms-core]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-04
blocked_from:
blocked_reason:
---

# SPEC-0108 — Declare pipeline task order in one place

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Declare the task order of each pipeline in one place, and remove the per-task order numbers and the copied processor result classes, so a pipeline can be read and reviewed as one sequence. Closes C-4 and C-9. (Review 2026-12-04, ticket 14)

## Log

- 2026-12-04 created
- 2026-12-05 06:03 — proposal gate passed; awaiting human approval
- 2026-12-05 06:13 — proposal approved by Toni Badertscher
- 2026-12-05 06:13 — proposal → design
- 2026-12-05 06:21 — design → plan
- 2026-12-05 06:21 — blocked: design ready for human review
- 2026-12-05 06:28 — unblocked → plan
- 2026-12-05 06:30 — plan → implement
- 2026-12-05 08:54 — verify run: pass
- 2026-12-05 08:54 — implement → verify
- 2026-12-05 10:28 — verify run: fail
- 2026-12-05 10:41 — verify run: pass
- 2026-12-05 10:42 — verify → done
- 2026-12-08 14:40 — archived
- 2026-12-08 14:51 — archived
