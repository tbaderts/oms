---
id: SPEC-0113
title: Stabilise and speed up oms-core integration tests
type: fix
status: done
awaiting:
autopilot: false
modules: [oms-core, oms-knowledge-base]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-06
blocked_from:
blocked_reason:
---

# SPEC-0113 — Stabilise and speed up oms-core integration tests

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

oms-core's integration tests time out under load (OutboxNudge, Replica, TwoInstance, PointerOutbox, Projection) and TwoInstanceIntegrationTest#contentionLeavesNothingDeadLettered is timing-dependent, so a red integration run has to be re-run alone before it is believed. Make these tests deterministic under load, and reuse Spring contexts across integration classes to cut start-ups, so integrationTest is reliable and faster. From SPEC-0091 and SPEC-0093 follow-ups and the SPEC-0097..0111 batch.

## Log

- 2026-12-06 created
- 2026-12-06 19:18 — set modules = oms-core, oms-knowledge-base
- 2026-12-06 19:18 — proposal gate passed; awaiting human approval
- 2026-12-06 19:22 — proposal approved by Toni Badertscher
- 2026-12-06 19:22 — proposal → design
- 2026-12-06 19:44 — blocked: design ready for requester review
- 2026-12-06 20:07 — unblocked → design
- 2026-12-06 20:09 — design → plan
- 2026-12-06 20:10 — plan → implement
- 2026-12-08 06:54 — verify run: fail
- 2026-12-08 07:10 — verify run: pass
- 2026-12-08 07:24 — implement → verify
- 2026-12-08 08:19 — verify run: pass
- 2026-12-08 08:19 — blocked: AC-5 not proven: full integrationTest wall time is 790 s on the final code (743-752 s before the review fixes), over the 720 s limit. No run was on an idle machine: the compose stack could not be stopped from the session, and a cockpit dev server and Playwright were running. Every other AC passes (AC-1 5/5, AC-2 10/10 under 8 spinners; 22 contexts, 18 instances, 502 cases). Needs an idle-machine measurement or a restated AC-5.
- 2026-12-08 11:16 — unblocked → verify
- 2026-12-08 11:16 — verify → done
- 2026-12-08 14:40 — archived
- 2026-12-08 14:51 — archived
