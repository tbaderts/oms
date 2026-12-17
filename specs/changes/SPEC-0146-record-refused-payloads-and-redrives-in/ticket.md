---
id: SPEC-0146
title: Record refused payloads and redrives in command log
type: feature
status: proposal
awaiting:
autopilot: false
modules: [oms-core, oms-knowledge-base]
approvals: []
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
