---
id: SPEC-0089
title: Derive expire time for every order from TIF
type: feature
status: done
awaiting:
autopilot: false
modules: [oms-contracts, oms-core, oms-ui, oms-knowledge-base]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-02
blocked_from:
blocked_reason:
---

# SPEC-0089 — Derive expire time for every order from TIF

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

in oms we have tiftimestamp and expiretime on the model. one of them is probably redundant and I think we probably don't need tiftimestamp. we need a timestamp to define when an order is safe to be expired and/or closed. all orders should have expire time calculated for that purpose, based on time in force

## Log

- 2026-12-02 created
- 2026-12-02 13:32 — autopilot on
- 2026-12-02 13:34 — autopilot switched off: no progress after 2 continuation prompts at stage proposal
- 2026-12-02 13:36 — set modules = oms-contracts, oms-core, oms-ui, oms-knowledge-base
- 2026-12-02 13:36 — proposal gate passed; awaiting human approval
- 2026-12-02 14:57 — proposal approved by Toni Badertscher
- 2026-12-02 14:57 — proposal → design
- 2026-12-02 14:57 — autopilot on
- 2026-12-02 15:00 — design → plan
- 2026-12-02 15:01 — blocked: Design ready for review (design.md): expire-time policy + AssignExpireTimeTask, single expireTime-based expiry query, Java startup backfill, changelog 025 drops tif_timestamp. Unblock to continue to plan.
- 2026-12-02 15:01 — unblocked → plan
- 2026-12-02 15:02 — plan → implement
- 2026-12-03 05:48 — autopilot switched off: no progress after 2 continuation prompts at stage implement
- 2026-12-03 05:53 — autopilot on
- 2026-12-03 06:09 — autopilot switched off: no progress after 2 continuation prompts at stage implement
- 2026-12-03 06:12 — verify run: pass
- 2026-12-03 06:12 — implement → verify
- 2026-12-03 06:16 — reopened at implement: Independent review: breaking query API change (tifTimestamp removed) not versioned per P-04; plus minor test/doc fixes
- 2026-12-03 06:41 — verify run: pass
- 2026-12-03 06:41 — implement → verify
- 2026-12-03 06:41 — verify → done
- 2026-12-03 06:41 — autopilot off
- 2026-12-04 13:28 — archived
