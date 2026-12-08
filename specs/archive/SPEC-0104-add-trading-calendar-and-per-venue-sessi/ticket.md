---
id: SPEC-0104
title: Add trading calendar and per-venue sessions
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

# SPEC-0104 — Add trading calendar and per-venue sessions

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Add a trading calendar and per-venue sessions for expiry and end of day, so orders expire correctly on holidays and when a second venue arrives. Closes C-6 and TD-9. (Review 2026-12-04, ticket 10)

## Log

- 2026-12-04 created
- 2026-12-05 06:04 — set modules = oms-core, oms-knowledge-base
- 2026-12-05 06:04 — proposal gate passed; awaiting human approval
- 2026-12-05 06:12 — proposal approved by Toni Badertscher
- 2026-12-05 06:12 — proposal → design
- 2026-12-05 06:24 — design → plan
- 2026-12-05 06:24 — blocked: design ready for human review
- 2026-12-05 06:28 — unblocked → plan
- 2026-12-05 06:31 — plan → implement
- 2026-12-06 05:02 — verify run: pass
- 2026-12-06 05:23 — verify run: pass
- 2026-12-06 05:24 — implement → verify
- 2026-12-06 05:24 — verify → done
- 2026-12-08 14:40 — archived
- 2026-12-08 14:51 — archived
