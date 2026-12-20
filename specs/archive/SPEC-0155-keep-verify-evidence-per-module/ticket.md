---
id: SPEC-0155
title: Keep verify evidence per module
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

# SPEC-0155 — Keep verify evidence per module

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Verification takes long. A change in one module after a verify run makes the whole run stale, so every module runs again, oms-core included (median 7.7 minutes, 15 minutes at the 90th percentile). Keep the evidence fingerprint per module, so that spec verify re-runs only the modules that changed and their consumers, and run independent modules concurrently. From the spec process analysis of 2026-12-17: 371 verify runs for 137 tickets.

## Log

- 2026-12-17 created
- 2026-12-19 13:40 — autopilot on (session d3592ce4)
- 2026-12-19 13:41 — set modules = spec-tooling, oms-knowledge-base
- 2026-12-19 13:41 — proposal gate passed; awaiting human approval
- 2026-12-19 13:53 — proposal approved by Toni Badertscher
- 2026-12-19 13:53 — proposal → design
- 2026-12-19 13:55 — design gate passed; awaiting human approval
- 2026-12-19 14:09 — design approved by Toni Badertscher
- 2026-12-19 14:09 — design → plan
- 2026-12-19 14:10 — plan → implement
- 2026-12-19 14:16 — autopilot off
- 2026-12-19 14:32 — verify run: pass
- 2026-12-19 14:32 — verify run: pass
- 2026-12-19 14:32 — implement → verify
- 2026-12-19 14:36 — reopened at implement: independent review round 1: a consumer listed first starts before its producer; an exception in a module run is recorded as a pass
- 2026-12-19 14:49 — verify run: pass
- 2026-12-19 14:49 — implement → verify
- 2026-12-19 14:50 — verify → done
- 2026-12-19 14:50 — autopilot off
- 2026-12-19 16:52 — archived
- 2026-12-20 06:31 — archived
