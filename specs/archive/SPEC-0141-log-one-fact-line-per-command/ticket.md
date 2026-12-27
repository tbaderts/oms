---
id: SPEC-0141
title: Log one fact line per command
type: refactor
status: done
awaiting:
autopilot: false
modules: [oms-core, oms-knowledge-base]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-17
blocked_from:
blocked_reason:
---

# SPEC-0141 — Log one fact line per command

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

The command path logs one INFO line per applied command with its business fields (for a create: account, symbol, side, quantity and price), one WARN line per refusal and one ERROR line per fault. The step lines, the pipeline summaries, the relay's Published line and the full command payloads move to DEBUG. CommandDispatcher puts commandId, correlationId, orderId and the command type in the MDC for every entry point: REST, Kafka and the schedulers. Closes R-23 and R-13. (Review 2026-12-16)

## Log

- 2026-12-17 created
- 2026-12-17 11:54 — From SPEC-0136 (design D8): since sessions have a lock limit, a lock timeout inside a pipeline task (LoadOrderTask, ValidateOrderTask) is logged at ERROR by TaskOrchestrator on every attempt, with a stack trace, while the Kafka retry listener logs the same retry at WARN until the 120th attempt. A concurrency failure in a task should not be an ERROR per attempt; decide the level here.
- 2026-12-19 14:03 — Maintainer 2026-12-19: incoming requests should also be available as JSON lines that are easy to read and can be replayed by a tool (mission-control). Reconcile with moving the payloads to DEBUG.
- 2026-12-19 14:11 — proposal gate passed; awaiting human approval
- 2026-12-19 14:20 — proposal approved by Toni Badertscher
- 2026-12-19 14:20 — proposal → design
- 2026-12-19 14:53 — design gate passed; awaiting human approval
- 2026-12-19 16:45 — design approved by Toni Badertscher
- 2026-12-19 16:45 — design → plan
- 2026-12-19 17:04 — plan → implement
- 2026-12-24 14:39 — verify run: fail
- 2026-12-24 14:58 — verify run: pass
- 2026-12-24 14:59 — implement → verify
- 2026-12-24 14:59 — verify → done
- 2026-12-25 08:56 — archived
