---
id: SPEC-0146
title: Record refused payloads and redrives in command log
type: feature
status: done
awaiting:
autopilot: false
modules: [oms-contracts, oms-core, oms-ui, oms-knowledge-base]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-17
blocked_from:
blocked_reason:
---

# SPEC-0146 — Record refused payloads and redrives in command log

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

The audit trail keeps what a refused command asked for. command_log gets a payload column (jsonb), filled for REFUSED and FAILED rows. A command refused for a missing role leaves a FORBIDDEN row. A redrive writes a command_log row with a source of its own, so that the fact outlives log retention. Closes R-9 and R-11. (Review 2026-12-16)

## Log

- 2026-12-17 created
- 2026-12-19 14:10 — set modules = oms-contracts, oms-core, oms-ui, oms-knowledge-base
- 2026-12-19 14:11 — proposal gate passed; awaiting human approval
- 2026-12-19 14:22 — proposal approved by Toni Badertscher
- 2026-12-19 14:22 — proposal → design
- 2026-12-19 15:22 — design gate passed; awaiting human approval
- 2026-12-19 16:45 — design approved by Toni Badertscher
- 2026-12-19 16:45 — design → plan
- 2026-12-19 17:05 — plan → implement
- 2026-12-25 13:21 — verify run: fail
- 2026-12-25 13:49 — verify run: pass
- 2026-12-25 13:49 — implement → verify
- 2026-12-25 13:49 — verify → done
- 2026-12-25 14:04 — archived
