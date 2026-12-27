---
id: SPEC-0147
title: Check event log completeness for every changed order
type: feature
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

# SPEC-0147 — Check event log completeness for every changed order

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

The completeness check covers every changed order, not a sample of 60. A set-based check over order_event_keys verifies, for every order changed since the last run, that orders.tx_nr equals the highest version and the number of keys, in one query that reads no snapshot, and reports through oms.event_log.inconsistent and oms.event_log.gaps. The sampled snapshot comparison stays. An alert fires when either gauge is above 0. Closes R-10. (Review 2026-12-16)

## Log

- 2026-12-17 created
- 2026-12-19 14:11 — proposal gate passed; awaiting human approval
- 2026-12-19 14:22 — proposal approved by Toni Badertscher
- 2026-12-19 14:22 — proposal → design
- 2026-12-19 15:08 — design gate passed; awaiting human approval
- 2026-12-19 16:45 — design approved by Toni Badertscher
- 2026-12-19 16:45 — design → plan
- 2026-12-19 17:05 — plan → implement
- 2026-12-25 14:45 — verify run: pass
- 2026-12-25 14:45 — implement → verify
- 2026-12-25 14:45 — verify → done
- 2026-12-26 07:53 — archived
