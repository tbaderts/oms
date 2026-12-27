---
id: SPEC-0143
title: Keep a running notional on the order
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

# SPEC-0143 — Keep a running notional on the order

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

The cost of a fill no longer grows with the number of fills before it. The order keeps a running notional, the sum of lastQty times lastPx, and avgPx is derived from it, for the order and for its tree, in place of sumNotionalByOrderId and sumNotionalByRootOrderId on every fill. A bust or a correction subtracts and adds. The reconciler compares the running value with the sum over the executions. Closes R-20. (Review 2026-12-16)

## Log

- 2026-12-17 created
- 2026-12-19 14:11 — proposal gate passed; awaiting human approval
- 2026-12-19 14:20 — proposal approved by Toni Badertscher
- 2026-12-19 14:20 — proposal → design
- 2026-12-19 14:42 — design gate passed; awaiting human approval
- 2026-12-19 16:45 — design approved by Toni Badertscher
- 2026-12-19 16:45 — design → plan
- 2026-12-19 17:03 — plan → implement
- 2026-12-24 17:45 — verify run: fail
- 2026-12-24 18:16 — verify run: pass
- 2026-12-24 18:16 — implement → verify
- 2026-12-24 18:16 — verify → done
- 2026-12-25 08:56 — archived
