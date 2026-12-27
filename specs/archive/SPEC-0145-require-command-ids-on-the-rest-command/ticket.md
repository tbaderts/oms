---
id: SPEC-0145
title: Require command ids on the REST command API
type: feature
status: done
awaiting:
autopilot: false
modules: [oms-contracts, oms-core, oms-knowledge-base]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-17
blocked_from:
blocked_reason:
---

# SPEC-0145 — Require command ids on the REST command API

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

A REST client that retries after a timeout cannot apply a command twice. The command API requires commandId on every command except the create, or accepts an Idempotency-Key header and copies it in. oms-core generates a correlationId at the boundary when the caller sends none. A fill resent with the same execId answers 409 duplicate-command, like a resent commandId, not 400. The contract changes first, in oms-contracts, and the clients in this repository send the ids. Closes R-6. (Review 2026-12-16)

## Log

- 2026-12-17 created
- 2026-12-19 14:11 — proposal gate passed; awaiting human approval
- 2026-12-19 14:22 — proposal approved by Toni Badertscher
- 2026-12-19 14:22 — proposal → design
- 2026-12-19 15:17 — reopened at proposal: Design found that oms-ui and mission control send only creates over REST, which stay exempt: AC-9 (a retried cancel in oms-ui) cannot be tested and both modules need no change
- 2026-12-19 15:17 — set modules = oms-contracts, oms-core, oms-knowledge-base
- 2026-12-19 15:17 — proposal gate passed; awaiting human approval
- 2026-12-19 15:17 — Proposal corrected once more before review: AC-6 and AC-7 no longer name the published message, which has no correlation id field
- 2026-12-19 16:45 — proposal approved by Toni Badertscher
- 2026-12-19 16:45 — proposal → design
- 2026-12-19 17:02 — design gate passed; awaiting human approval (policy exceptions: P-04)
- 2026-12-19 17:02 — design approved by Toni Badertscher
- 2026-12-19 17:02 — design → plan
- 2026-12-19 17:10 — plan → implement
- 2026-12-25 11:51 — verify run: fail
- 2026-12-25 11:51 — implement → verify
- 2026-12-25 11:51 — reopened at implement: T-8 was ticked by mistake: the full verify failed on one oms-streaming-service test (OtlpExportIntegrationTest timeout)
- 2026-12-25 12:05 — verify run: fail
- 2026-12-25 12:23 — verify run: pass
- 2026-12-25 12:23 — implement → verify
- 2026-12-25 12:23 — verify → done
- 2026-12-25 13:05 — archived
