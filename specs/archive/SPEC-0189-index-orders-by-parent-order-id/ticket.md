---
id: SPEC-0189
title: Index orders by parent order id
type: fix
status: done
awaiting:
autopilot: false
modules: [oms-core, oms-knowledge-base]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-30
blocked_from:
blocked_reason:
---

# SPEC-0189 — Index orders by parent order id

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

T-2 of the oms-core architecture review (specs/docs/oms-core-architecture-review-2026-12-30.md, finding 2): Index orders.parent_order_id. No changelog creates an index on it, and every placement and the cancel and replace checks search by it while they hold the lock on the root order, so their cost grows with the whole table. Change: a new changelog with a concurrent, partial index on parent_order_id where it is not null. Done when: query plans on a filled table use the index for every query in finding 2.

## Log

- 2026-12-30 created
- 2026-12-30 12:25 — proposal gate passed; awaiting human approval
- 2026-12-30 12:41 — proposal approved by Toni Badertscher
- 2026-12-30 12:41 — proposal → design
- 2026-12-30 13:42 — design gate passed; awaiting human approval
- 2026-12-30 17:09 — design approved by Toni Badertscher
- 2026-12-30 17:09 — design → plan
- 2026-12-30 17:28 — plan → implement
- 2026-12-30 17:38 — implement → verify
- 2026-12-30 18:26 — verify run: pass
- 2026-12-30 18:27 — verify run: pass
- 2026-12-30 18:27 — verify → done
- 2026-12-30 20:26 — archived
