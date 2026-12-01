---
id: SPEC-0030
title: Implement execution bust and correction
type: feature
status: done
awaiting:
autopilot: false
modules: [oms-contracts, oms-core, oms-streaming-service, oms-knowledge-base]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-10-30
blocked_from:
blocked_reason:
---

# SPEC-0030 — Implement execution bust and correction

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Address finding 14 of the architecture review (oms-core/docs/architecture-review-2026-10-30.md): ExecutionBustCmd and ExecutionWhackCmd exist in the contracts with no processor, so an unknown command goes to the dead-letter topic and booking cannot handle corrections. Implement bust and correction as lifecycle actions on the execution that reverse or replace its quantities on the order, define what a bust and a correction publish on the execution topics as change E5 of the booking paper asks, and ripple the change upward once order trees exist.

## Log

- 2026-10-30 created
- 2026-11-07 12:48 — Builds on SPEC-0044 (execution lifecycle in the order event log): exec_id, the EXEC_* event types, the execution status and the FILLED to LIVE transition come from there.
- 2026-11-30 11:16 — autopilot on
- 2026-11-30 11:19 — set modules = oms-contracts, oms-core, oms-knowledge-base
- 2026-11-30 11:19 — proposal gate passed; awaiting human approval
- 2026-11-30 11:20 — proposal approved by Toni Badertscher
- 2026-11-30 11:20 — proposal → design
- 2026-11-30 11:24 — design → plan
- 2026-11-30 11:24 — blocked: Design ready for review before planning (design.md). Key decisions: D1 a sibling ExecutionLifecycleCommandProcessor; D2 oms_order_executions and the projection row go through ProjectTask, so the appender no longer stages the OrderExecution itself (changes a SPEC-0044 test); D3 a bust record reuses the original execId with ExecType H and execRefId; D4 bust on oms_executions as a full payload, correction as a pointer to the correcting execution (stored ExecType G); D5 placeQty footprint = filled + open; D7 a corrected execution can't be busted (bust the correcting one); new client events CHILD_EXEC_BUST and CHILD_EXEC_CORRECT; cmd API 3.7.0, query 2.11.0, no migration. Unblock to continue, or add a note with changes.
- 2026-11-30 11:42 — unblocked → plan
- 2026-11-30 11:43 — plan → implement
- 2026-11-30 15:13 — verify run: pass
- 2026-11-30 15:13 — implement → verify
- 2026-11-30 15:15 — verify run: pass
- 2026-11-30 15:21 — reopened at design: Independent review: (1) REST refusals answer with a CommandResult, while AC-6 requires a problem detail (design text drifted); (2) oms-streaming-service maps ExecType G to CORRECTED, so the live blotter shows the correcting execution as CORRECTED and never marks the corrected one; what a correction publishes on oms_executions needs a decision; (3) a bust that reopens a market order under a pending client cancel resolves it CXL_REJ with a false reason.
- 2026-11-30 15:22 — set modules = oms-contracts, oms-core, oms-streaming-service, oms-knowledge-base
- 2026-11-30 15:22 — design → plan
- 2026-11-30 15:22 — blocked: Design reopened after the independent review; please review before planning: D9 REST refusals of bust/whack/correct become 400 problem details (urn:oms:error:execution-refused), as AC-6 requires; D10 a correction also publishes the corrected execution on oms_executions (full payload, ExecType G, execRefId = itself), and oms-streaming-service reads status by the rule 'execRefId = own execId -> taken off (H busted, G corrected), execRefId = another -> correcting (applied)', so the live blotter matches the execution search (oms-streaming-service added to the modules); D11 a bust that reopens a market order under a pending client cancel leaves the client CXL_REJ with an honest reason, and the desk asks again. Unblock to continue, or add a note with changes.
- 2026-11-30 15:24 — unblocked → plan
- 2026-11-30 15:24 — plan → implement
- 2026-11-30 15:43 — verify run: pass
- 2026-11-30 15:44 — implement → verify
- 2026-11-30 15:48 — verify run: pass
- 2026-11-30 15:49 — verify → done
- 2026-11-30 15:49 — autopilot off
- 2026-12-01 06:11 — archived
