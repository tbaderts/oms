---
id: SPEC-0103
title: Add pre-trade limits per account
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

# SPEC-0103 — Add pre-trade limits per account

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Add pre-trade limits per account for order size, notional and open exposure, so an order beyond its account limits is refused at creation. Depends on the validation rules ticket and on the price service. Closes C-2. (Review 2026-12-04, ticket 9)

## Log

- 2026-12-04 created
- 2026-12-05 06:04 — set modules = oms-core, oms-knowledge-base
- 2026-12-05 06:04 — proposal gate passed; awaiting human approval
- 2026-12-05 06:12 — proposal approved by Toni Badertscher
- 2026-12-05 06:12 — proposal → design
- 2026-12-05 06:22 — design → plan
- 2026-12-05 06:22 — blocked: design ready for human review
- 2026-12-05 06:28 — unblocked → plan
- 2026-12-05 06:31 — plan → implement
- 2026-12-05 13:52 — verify run: pass
- 2026-12-05 13:52 — implement → verify
- 2026-12-05 14:10 — verify run: pass
- 2026-12-05 14:10 — verify → done
- 2026-12-08 14:40 — archived
- 2026-12-08 14:51 — archived
