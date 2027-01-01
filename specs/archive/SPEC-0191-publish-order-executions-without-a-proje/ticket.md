---
id: SPEC-0191
title: Publish order executions without a projection table
type: refactor
status: done
awaiting:
autopilot: false
modules: [oms-contracts, oms-core, oms-knowledge-base]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-30
blocked_from:
blocked_reason:
---

# SPEC-0191 — Publish order executions without a projection table

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

I think we need to query order and execution, but not the projection. the purpose of the projection is specifically for use cases like booking on downstream systems, so they don't need to query the order details when they need to book the fill. other than that, nobody needs to query the projection in the database itself, it doesn't need to replicate to the query db

## Log

- 2026-12-30 created
- 2026-12-30 12:33 — proposal gate passed; awaiting human approval
- 2026-12-30 12:41 — proposal approved by Toni Badertscher
- 2026-12-30 12:41 — proposal → design
- 2026-12-30 18:36 — design gate passed; awaiting human approval
- 2026-12-30 18:38 — design approved by Toni Badertscher
- 2026-12-30 18:38 — design → plan
- 2026-12-30 20:24 — plan → implement
- 2026-12-30 21:25 — implement → verify
- 2026-12-30 22:50 — verify run: fail
- 2026-12-30 22:56 — verify run: pass
- 2026-12-30 22:57 — verify → done
- 2027-01-01 08:05 — archived
