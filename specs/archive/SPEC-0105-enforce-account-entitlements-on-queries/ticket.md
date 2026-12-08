---
id: SPEC-0105
title: Enforce account entitlements on queries and streams
type: feature
status: done
awaiting:
autopilot: false
modules: [oms-contracts, oms-core, oms-streaming-service, oms-ui, oms-knowledge-base]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-04
blocked_from:
blocked_reason:
---

# SPEC-0105 — Enforce account entitlements on queries and streams

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Enforce account entitlements on queries and streams, so a reader sees only the orders and executions of the accounts they are entitled to. Depends on the authentication ticket. Closes S-4. (Review 2026-12-04, ticket 11)

## Log

- 2026-12-04 created
- 2026-12-05 06:04 — set modules = oms-contracts, oms-core, oms-streaming-service, oms-ui, oms-knowledge-base
- 2026-12-05 06:04 — proposal gate passed; awaiting human approval
- 2026-12-05 06:12 — proposal approved by Toni Badertscher
- 2026-12-05 06:12 — proposal → design
- 2026-12-05 06:24 — design → plan
- 2026-12-05 06:24 — blocked: design ready for human review
- 2026-12-05 06:28 — unblocked → plan
- 2026-12-05 06:32 — plan → implement
- 2026-12-06 11:34 — verify run: pass
- 2026-12-06 11:35 — implement → verify
- 2026-12-06 11:35 — verify → done
- 2026-12-08 14:40 — archived
- 2026-12-08 14:51 — archived
