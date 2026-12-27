---
id: SPEC-0142
title: Batch outbox relay reads and index event versions
type: fix
status: done
awaiting:
autopilot: false
modules: [oms-core, oms-knowledge-base]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-17
blocked_from:
blocked_reason:
---

# SPEC-0142 — Batch outbox relay reads and index event versions

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

A published message costs the same whatever the number of events of its order. order_events gets an index on (order_id, version) in place of idx_order_events_order_id. The relay reads a batch's snapshots and executions in one query each and deletes the acknowledged rows in one statement. Then OUTBOX_BATCH_SIZE is raised, and the relay's throughput is measured before and after. Closes R-19. (Review 2026-12-16)

## Log

- 2026-12-17 created
- 2026-12-19 14:11 — proposal gate passed; awaiting human approval
- 2026-12-19 14:20 — proposal approved by Toni Badertscher
- 2026-12-19 14:20 — proposal → design
- 2026-12-19 14:33 — reopened at proposal: AC-9 cannot be met as worded: the load suite runs against the compose stack, where no backlog of 20,000 outbox rows can be built, because fills only exist once the relay has published the orders. The measurement needs a harness that pauses the relay; AC-9 is reworded to that.
- 2026-12-19 14:33 — proposal gate passed; awaiting human approval
- 2026-12-19 14:35 — proposal approved by Toni Badertscher
- 2026-12-19 14:35 — proposal → design
- 2026-12-19 14:37 — design gate passed; awaiting human approval
- 2026-12-19 14:38 — design approved by Toni Badertscher
- 2026-12-19 14:38 — design → plan
- 2026-12-19 14:49 — plan → implement
- 2026-12-24 17:06 — verify run: pass
- 2026-12-24 17:06 — implement → verify
- 2026-12-24 17:06 — verify → done
- 2026-12-25 08:56 — archived
