---
id: SPEC-0130
title: Serve user entitlements from oms-core
type: refactor
status: done
awaiting:
autopilot: false
modules: [oms-contracts, oms-core, oms-ui]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-15
blocked_from:
blocked_reason:
---

# SPEC-0130 — Serve user entitlements from oms-core

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Follow-up from SPEC-0129: oms-ui copies oms-core's authorization rules (Order Entry needs oms-client, Outbox and Dead letters need oms-ops) to decide which tabs to show. Remove the duplicate: oms-core serves what the signed-in user may do (e.g. GET /api/query/me with the allowed command types and admin access), derived from the rules it enforces, and oms-ui decides only from that answer, without reading roles from the token.

## Log

- 2026-12-15 created
- 2026-12-15 09:19 — autopilot on
- 2026-12-15 09:20 — proposal gate passed; awaiting human approval
- 2026-12-15 09:24 — proposal approved by Toni Badertscher
- 2026-12-15 09:24 — proposal → design
- 2026-12-15 09:27 — design → plan
- 2026-12-15 09:27 — blocked: Design ready for review (design.md): GET /api/query/me derived from CommandAuthorizer's registry roles and SecurityConfig.ADMIN_ROLE, with an agreement test over all 16 role sets; oms-ui drops token roles and rolesClaim. Unblock to continue with the plan.
- 2026-12-15 09:34 — unblocked → plan
- 2026-12-15 09:34 — plan → implement
- 2026-12-15 10:11 — verify run: fail
- 2026-12-15 10:14 — verify run: pass
- 2026-12-15 10:14 — implement → verify
- 2026-12-15 10:14 — verify → done
- 2026-12-15 10:14 — autopilot off
- 2026-12-25 08:56 — archived
