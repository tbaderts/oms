---
id: SPEC-0135
title: Keep refused venue facts for an operator
type: feature
status: done
awaiting:
autopilot: false
modules: [oms-core, oms-knowledge-base]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-17
blocked_from:
blocked_reason:
---

# SPEC-0135 — Keep refused venue facts for an operator

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

A fill, accept, cancel or reject reported by the venue that oms-core refuses is no longer acknowledged and forgotten. Decide per command type whether a refusal is final. For the venue's facts (ExecutionCreateCmd, OrderAcceptCmd, OrderCancelCmd, OrderRejectCmd) a refusal goes to the dead-letter topic or to a suspense table, with its payload and reason, so that an operator can apply or book it. An alert fires on every one. Closes R-5. (Review 2026-12-16)

## Log

- 2026-12-17 created
- 2026-12-17 08:58 — autopilot on
- 2026-12-17 09:02 — proposal gate passed; awaiting human approval
- 2026-12-17 09:03 — proposal approved by Toni Badertscher
- 2026-12-17 09:03 — proposal → design
- 2026-12-17 09:08 — reopened at proposal: Design D3: a repeated fill (execId already stored) must be refused before validation, with the reason 'Execution already applied', or an acknowledged repeat is logged with a misleading reason. That changes the refusal message of this one case on REST too, so AC-5 (REST answers unchanged) and AC-4 need one clause each.
- 2026-12-17 09:08 — proposal gate passed; awaiting human approval
- 2026-12-17 09:19 — proposal approved by Toni Badertscher
- 2026-12-17 09:19 — proposal → design
- 2026-12-17 09:19 — design → plan
- 2026-12-17 09:19 — blocked: Design ready for review before planning: design.md (D1 dead-letter by throwing from the listener, D2 required refusal attribute per command type, D3 repeated fill refused early by a new DeduplicateExecutionTask). Unblock to continue with the plan; add a note for changes.
- 2026-12-17 09:26 — unblocked → plan
- 2026-12-17 09:27 — plan → implement
- 2026-12-17 10:06 — verify run: fail
- 2026-12-17 10:11 — autopilot switched off: no progress after 2 continuation prompts at stage implement
- 2026-12-17 10:28 — verify run: pass
- 2026-12-17 10:29 — implement → verify
- 2026-12-17 10:29 — verify → done
- 2026-12-17 10:29 — autopilot off
- 2026-12-25 08:56 — archived
