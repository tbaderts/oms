---
id: SPEC-0098
title: Separate client and venue commands by role
type: feature
status: done
awaiting:
autopilot: false
modules: [oms-core, oms-contracts]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-04
blocked_from:
blocked_reason:
---

# SPEC-0098 — Separate client and venue commands by role

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Separate client commands from venue commands by role, and restrict the actuator and admin endpoints, so a client cannot accept, reject, fill, bust or correct its own orders. Follows the authentication ticket. Closes S-1 and S-3. (Review 2026-12-04, ticket 4)

## Log

- 2026-12-04 created
- 2026-12-05 06:05 — proposal gate passed; awaiting human approval
- 2026-12-05 06:11 — proposal approved by Toni Badertscher
- 2026-12-05 06:11 — proposal → design
- 2026-12-05 06:21 — design → plan
- 2026-12-05 06:21 — blocked: design ready for human review
- 2026-12-05 06:28 — unblocked → plan
- 2026-12-05 06:32 — plan → implement
- 2026-12-06 08:31 — verify run: fail
- 2026-12-06 08:34 — verify run: pass
- 2026-12-06 08:34 — implement → verify
- 2026-12-06 08:34 — verify → done
- 2026-12-08 14:40 — archived
- 2026-12-08 14:51 — archived
