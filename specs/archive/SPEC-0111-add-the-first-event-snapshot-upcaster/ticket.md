---
id: SPEC-0111
title: Add the first event snapshot upcaster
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

# SPEC-0111 — Add the first event snapshot upcaster

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Write and test the first upcaster for order event snapshots, so that a rename or type change of an Order field can be made without breaking the reading of older events. Closes C-5. (Review 2026-12-04, ticket 17)

## Log

- 2026-12-04 created
- 2026-12-05 06:04 — proposal gate passed; awaiting human approval
- 2026-12-05 06:13 — proposal approved by Toni Badertscher
- 2026-12-05 06:13 — proposal → design
- 2026-12-05 06:23 — design → plan
- 2026-12-05 06:23 — blocked: design ready for human review
- 2026-12-05 06:28 — unblocked → plan
- 2026-12-05 06:31 — plan → implement
- 2026-12-05 11:56 — verify run: pass
- 2026-12-05 11:56 — implement → verify
- 2026-12-05 12:15 — verify run: pass
- 2026-12-05 12:15 — verify → done
- 2026-12-08 14:40 — archived
- 2026-12-08 14:51 — archived
