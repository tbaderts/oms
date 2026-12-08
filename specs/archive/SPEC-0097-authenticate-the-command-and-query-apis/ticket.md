---
id: SPEC-0097
title: Authenticate the command and query APIs
type: feature
status: done
awaiting:
autopilot: false
modules: [oms-contracts, oms-core, oms-streaming-service, oms-ui, mission-control]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-04
blocked_from:
blocked_reason:
---

# SPEC-0097 — Authenticate the command and query APIs

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Authenticate the command and query APIs as an OAuth2 resource server and record the caller as the principal of each event, so the audit trail says who entered or changed an order. Closes S-1 and S-2. (Review 2026-12-04, ticket 3)

## Log

- 2026-12-04 created
- 2026-12-05 06:04 — set modules = oms-contracts, oms-core, oms-streaming-service, oms-ui
- 2026-12-05 06:09 — Open questions answered by the requester 2026-12-05: interim authenticate-only accepted with SPEC-0098 directly after; principal not added to Avro messages.
- 2026-12-05 06:09 — proposal gate passed; awaiting human approval
- 2026-12-05 06:11 — proposal approved by Toni Badertscher
- 2026-12-05 06:11 — proposal → design
- 2026-12-05 06:23 — design → plan
- 2026-12-05 06:23 — blocked: design ready for human review
- 2026-12-05 06:28 — unblocked → plan
- 2026-12-05 06:32 — plan → implement
- 2026-12-06 06:30 — verify run: pass
- 2026-12-06 06:31 — implement → verify
- 2026-12-06 06:36 — reopened at implement: Review: mission-control OmsClient calls the API without a token; stale AuthorizeModal docs; minor fixes
- 2026-12-06 06:37 — set modules = oms-contracts, oms-core, oms-streaming-service, oms-ui, mission-control
- 2026-12-06 07:10 — verify run: pass
- 2026-12-06 07:15 — verify run: pass
- 2026-12-06 07:15 — implement → verify
- 2026-12-06 07:15 — verify → done
- 2026-12-08 14:40 — archived
- 2026-12-08 14:41 — archived
- 2026-12-08 14:51 — archived
