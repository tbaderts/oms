---
id: SPEC-0184
title: Overhaul the knowledge base for the current architecture
type: chore
status: done
awaiting:
autopilot: false
modules: [oms-knowledge-base, oms-core, oms-price-service, oms-streaming-service]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-28
blocked_from:
blocked_reason:
---

# SPEC-0184 — Overhaul the knowledge base for the current architecture

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Review all of oms-knowledge-base documents. Run a loop until everything is complete, start multiple agents as needed. Make sure the following criteria is met: (1) remove reviews from knowledge-base; (2) delete outdated docs and concepts; (3) evaluate all tech debt entries and remove obsolete ones; (4) exhaustive, complete list of capabilities; (5) full set of functional and non-functional requirements. There should be concept docs covering the following topics: idempotence; transactions & locking; event sourcing principles, aggregates; order tree handling; kafka consumer & producer setup, retry/error handling, dead letter topic; remove any outdated concepts that are not covered by the current architecture. Architecture/framework documentation should cover: core architecture; cqrs; command & query api; messaging; state machine; validations; task orchestrator, pipelines; event log. For the knowledge server semantic layer, suggest how we can improve the knowledge base to support the semantic capabilities.

## Log

- 2026-12-28 created
- 2026-12-28 22:13 — autopilot on (session af5b6f47)
- 2026-12-28 22:22 — set modules = oms-knowledge-base, oms-core, oms-price-service
- 2026-12-28 22:22 — proposal gate passed; awaiting human approval
- 2026-12-28 22:33 — proposal approved by Toni Badertscher
- 2026-12-28 22:33 — proposal → design
- 2026-12-28 22:35 — design gate passed; awaiting human approval
- 2026-12-28 22:38 — design approved by Toni Badertscher
- 2026-12-28 22:38 — design → plan
- 2026-12-28 22:39 — set modules = oms-knowledge-base, oms-core, oms-price-service, oms-streaming-service
- 2026-12-28 22:39 — plan → implement
- 2026-12-29 00:27 — implement → verify
- 2026-12-29 00:51 — verify run: fail
- 2026-12-29 01:42 — verify run: pass
- 2026-12-29 01:42 — verify → done
- 2026-12-29 01:42 — autopilot off
- 2026-12-29 07:34 — archived
