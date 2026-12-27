---
id: SPEC-0160
title: Report process metrics with spec stats
type: feature
status: done
awaiting:
autopilot: false
modules: [spec-tooling, oms-knowledge-base]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-17
blocked_from:
blocked_reason:
---

# SPEC-0160 — Report process metrics with spec stats

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Do we need evals for our skills? Start with measurement: a spec stats command that reports, from the ticket logs and evidence files, the lead time per stage, the human wait, verify runs and failed runs per ticket, reopens by cause, blocks by reason and verify command durations, as text and as JSON, so that a change to a skill or to the engine can be judged by its effect. From the spec process analysis of 2026-12-17, which computed these numbers by hand.

## Log

- 2026-12-17 created
- 2026-12-19 14:11 — set modules = spec-tooling, oms-knowledge-base
- 2026-12-19 14:11 — proposal gate passed; awaiting human approval
- 2026-12-19 14:23 — proposal approved by Toni Badertscher
- 2026-12-19 14:23 — proposal → design
- 2026-12-19 14:46 — design gate passed; awaiting human approval
- 2026-12-19 16:46 — design approved by Toni Badertscher
- 2026-12-19 16:46 — design → plan
- 2026-12-19 17:07 — plan → implement
- 2026-12-26 11:22 — implement → verify
- 2026-12-26 11:37 — verify run: pass
- 2026-12-26 11:37 — verify → done
- 2026-12-26 18:16 — archived
