---
id: SPEC-0088
title: Clarify txNr as the published event sequence
type: refactor
status: done
awaiting:
autopilot: false
modules: [oms-contracts, oms-core, oms-streaming-service]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-02
blocked_from:
blocked_reason:
---

# SPEC-0088 — Clarify txNr as the published event sequence

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

txnr is an attribute on entities that was originally supposed to carry a sequence or transaction number (hence the name). I don't think it's used properly at the moment, but I think that entity events that are published should carry the sequence number of the transaction that altered the state of the object? or do we have some other mechanism that addresses that already?

## Log

- 2026-12-02 created
- 2026-12-02 13:16 — autopilot on
- 2026-12-02 13:17 — set modules = oms-contracts, oms-core, oms-streaming-service
- 2026-12-02 13:17 — proposal gate passed; awaiting human approval
- 2026-12-02 13:28 — proposal approved by Toni Badertscher
- 2026-12-02 13:28 — proposal → design
- 2026-12-02 13:30 — design → plan
- 2026-12-02 13:30 — blocked: Design ready for review (design.md). Unblock to continue with the plan.
- 2026-12-02 13:32 — unblocked → plan
- 2026-12-02 13:33 — plan → implement
- 2026-12-02 13:33 — blocked: Implement can't start: the pre-tool hook blocks every oms-* module edit while SPEC-0089 (another session, autopilot) is before its plan gate. Plan and design are done; no code is written yet (T-1 not started). Unblock once SPEC-0089 has passed its plan gate, or once SPEC-0089's autopilot is turned off.
- 2026-12-02 13:54 — unblocked → implement
- 2026-12-02 13:59 — autopilot switched off: no progress after 2 continuation prompts at stage implement
- 2026-12-02 14:18 — verify run: pass
- 2026-12-02 14:19 — implement → verify
- 2026-12-02 14:34 — verify run: pass
- 2026-12-02 14:34 — verify → done
- 2026-12-02 14:34 — autopilot off
- 2026-12-04 13:28 — archived
