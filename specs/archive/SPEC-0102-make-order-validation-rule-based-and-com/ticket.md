---
id: SPEC-0102
title: Make order validation rule-based and complete
type: feature
status: done
awaiting:
autopilot: false
modules: [oms-core, oms-knowledge-base]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-04
blocked_from:
blocked_reason:
---

# SPEC-0102 — Make order validation rule-based and complete

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Turn order validation into data-driven rules with one test per rule, and add the missing checks: positive price and stop price, and instrument and account checked against reference data. Closes C-2 and TD-4. (Review 2026-12-04, ticket 8)

## Log

- 2026-12-04 created
- 2026-12-05 06:04 — set modules = oms-core, oms-knowledge-base
- 2026-12-05 06:04 — proposal gate passed; awaiting human approval
- 2026-12-05 06:12 — proposal approved by Toni Badertscher
- 2026-12-05 06:12 — proposal → design
- 2026-12-05 06:23 — design → plan
- 2026-12-05 06:23 — blocked: design ready for human review
- 2026-12-05 06:28 — unblocked → plan
- 2026-12-05 06:30 — plan → implement
- 2026-12-05 12:44 — verify run: pass
- 2026-12-05 12:44 — implement → verify
- 2026-12-05 13:00 — verify run: pass
- 2026-12-05 13:00 — verify → done
- 2026-12-08 14:40 — archived
- 2026-12-08 14:51 — archived
