---
id: SPEC-0141
title: Log one fact line per command
type: refactor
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

# SPEC-0141 — Log one fact line per command

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

The command path logs one INFO line per applied command with its business fields (for a create: account, symbol, side, quantity and price), one WARN line per refusal and one ERROR line per fault. The step lines, the pipeline summaries, the relay's Published line and the full command payloads move to DEBUG. CommandDispatcher puts commandId, correlationId, orderId and the command type in the MDC for every entry point: REST, Kafka and the schedulers. Closes R-23 and R-13. (Review 2026-12-16)

## Log

- 2026-12-17 created
- 2026-12-17 11:54 — From SPEC-0136 (design D8): since sessions have a lock limit, a lock timeout inside a pipeline task (LoadOrderTask, ValidateOrderTask) is logged at ERROR by TaskOrchestrator on every attempt, with a stack trace, while the Kafka retry listener logs the same retry at WARN until the 120th attempt. A concurrency failure in a task should not be an ERROR per attempt; decide the level here.
