---
id: SPEC-0158
title: Queue verify runs that share a module
type: feature
status: blocked
awaiting:
autopilot: false
modules: [spec-tooling, oms-knowledge-base]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-17
blocked_from: verify
blocked_reason: AC-12: the queue tests have not run on Windows; the maintainer chose on 2026-12-26 to skip that run for now. Everything else is verified
---

# SPEC-0158 — Queue verify runs that share a module

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

I would like to run more in parallel; now I do many things sequentially to avoid conflicts. Two sessions that run spec verify in the same module delete each other's build output and the run fails, and the oms-core integration tests time out when several heavy runs share the machine. Make spec verify wait in a queue for a module that another run is using, and for modules marked as heavy for the whole machine, and show that a run is queued and behind which ticket.

## Log

- 2026-12-17 created
- 2026-12-19 14:11 — set modules = spec-tooling, oms-knowledge-base
- 2026-12-19 14:11 — proposal gate passed; awaiting human approval
- 2026-12-19 14:23 — proposal approved by Toni Badertscher
- 2026-12-19 14:23 — proposal → design
- 2026-12-19 15:04 — design gate passed; awaiting human approval
- 2026-12-19 16:46 — design approved by Toni Badertscher
- 2026-12-19 16:46 — design → plan
- 2026-12-19 17:07 — plan → implement
- 2026-12-26 10:05 — implement → verify
- 2026-12-26 10:44 — verify run: pass
- 2026-12-26 10:45 — AC-12: the queue tests pass on Linux; the Windows run is open and needs the maintainer's decision
- 2026-12-26 11:14 — blocked: AC-12: the queue tests have not run on Windows; the maintainer chose on 2026-12-26 to skip that run for now. Everything else is verified
