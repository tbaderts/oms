---
id: SPEC-0143
title: Keep a running notional on the order
type: fix
status: proposal
awaiting:
autopilot: false
modules: [oms-core, oms-knowledge-base]
approvals: []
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
