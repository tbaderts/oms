---
id: SPEC-0092
title: Review streaming-service memory of past orders
type: fix
status: done
awaiting:
autopilot: false
modules: [oms-streaming-service]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-03
blocked_from:
blocked_reason:
---

# SPEC-0092 — Review streaming-service memory of past orders

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

oms-streaming-service seems to have some built in memory for past orders. I noticed that when cleaning oms tables, streaming-service still delivers them to ui. I'm not sure why we have this memory and if we really need it.

## Log

- 2026-12-03 created
- 2026-12-03 12:17 — autopilot on
- 2026-12-03 12:18 — set type = fix
- 2026-12-03 12:18 — proposal gate passed; awaiting human approval
- 2026-12-03 12:25 — proposal approved by Toni Badertscher
- 2026-12-03 12:25 — proposal → design
- 2026-12-03 12:27 — design → plan
- 2026-12-03 12:27 — blocked: Design ready for review (design.md): replay sinks -> multicast directBestEffort, live attached before snapshot via Flux.mergeSequential with de-dup after the merge, both receivers start at latest, dead streaming.buffer config removed. Unblock to continue with the plan.
- 2026-12-03 12:30 — unblocked → plan
- 2026-12-03 12:30 — plan → implement
- 2026-12-03 12:38 — verify run: pass
- 2026-12-03 12:38 — implement → verify
- 2026-12-03 12:41 — autopilot switched off: no progress after 2 continuation prompts at stage verify
- 2026-12-03 12:44 — autopilot on
- 2026-12-03 12:45 — verify run: pass
- 2026-12-03 12:45 — verify → done
- 2026-12-03 12:45 — autopilot off
- 2026-12-04 13:28 — archived
