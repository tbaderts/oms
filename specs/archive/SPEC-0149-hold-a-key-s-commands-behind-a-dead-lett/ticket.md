---
id: SPEC-0149
title: Hold a key's commands behind a dead letter
type: feature
status: done
awaiting:
autopilot: false
modules: [oms-contracts, oms-core, oms-streaming-service, oms-knowledge-base]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-17
blocked_from:
blocked_reason:
---

# SPEC-0149 — Hold a key's commands behind a dead letter

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

A dead-lettered command no longer lets the later commands of the same order tree be applied without anyone noticing. Smallest step: the dead-letter alert's runbook says to check the same key's later commands in the command log. Stronger: a small table of held root order ids, written when a command is dead-lettered and cleared by its redrive; the listener sends a command for a held key to the dead-letter topic too, so that a redrive in offset order restores the sequence. The proposal chooses between them. Also state in the Kafka contract that consumers ignore a version at or below the last one they applied for an order, and test that in oms-streaming-service. Closes R-7 and R-8. (Review 2026-12-16)

## Log

- 2026-12-17 created
- 2026-12-19 14:10 — set modules = oms-contracts, oms-core, oms-streaming-service, oms-knowledge-base
- 2026-12-19 14:11 — proposal gate passed; awaiting human approval
- 2026-12-19 14:22 — proposal approved by Toni Badertscher
- 2026-12-19 14:22 — proposal → design
- 2026-12-19 15:26 — design gate passed; awaiting human approval
- 2026-12-19 16:46 — design approved by Toni Badertscher
- 2026-12-19 16:46 — design → plan
- 2026-12-19 17:07 — plan → implement
- 2026-12-25 16:03 — verify run: fail
- 2026-12-25 16:25 — verify run: fail
- 2026-12-25 16:33 — verify run: fail
- 2026-12-25 16:53 — verify run: pass
- 2026-12-25 16:53 — implement → verify
- 2026-12-25 16:54 — verify → done
- 2026-12-26 07:53 — archived
