---
id: SPEC-0116
title: Profile the order create path
type: spike
status: done
awaiting:
autopilot: false
modules: [oms-core, oms-knowledge-base]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-08
blocked_from:
blocked_reason:
---

# SPEC-0116 — Profile the order create path

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Find where the synchronous order create path spends its 85-105 ms median per create (about 1.4 ms on 2026-11-08), using the Tempo pipeline and task spans, before tuning anything. (Follow-up of SPEC-0101)

## Log

- 2026-12-08 created
- 2026-12-09 06:14 — proposal gate passed; awaiting human approval
- 2026-12-09 06:14 — proposal approved by Toni Badertscher
- 2026-12-09 06:14 — proposal → design
- 2026-12-09 06:20 — blocked: design ready for requester review
- 2026-12-09 11:34 — unblocked → design
- 2026-12-09 11:37 — design → plan
- 2026-12-09 11:37 — plan → implement
- 2026-12-09 11:54 — blocked: commit stop T-10: T-1..T-9 done and green; requester reviews, commits and pushes, then the measured runs T-11/T-12 on a quiet machine (exact commands in tasks.md Notes)
- 2026-12-09 14:30 — unblocked → implement
- 2026-12-09 15:02 — verify run: pass
- 2026-12-09 15:23 — verify run: pass
- 2026-12-09 15:24 — implement → verify
- 2026-12-09 15:24 — verify → done
- 2026-12-25 08:56 — archived
