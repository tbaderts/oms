---
id: SPEC-0174
title: Recover the blotter after a stream error
type: fix
status: done
awaiting:
autopilot: false
modules: [oms-ui, oms-streaming-service, oms-knowledge-base]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-25
blocked_from:
blocked_reason:
---

# SPEC-0174 — Recover the blotter after a stream error

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

After its stream ends with an error while the connection stays up (oms-core unavailable, subscriber overflow, expired token), a live blotter recovers without the user pressing Retry, with a backoff, and makes clear meanwhile that its rows are not live. Today it stays frozen while the status reads connected, although the streaming docs say it reconnects. The error also stays on screen after a new subscription works, for example after changing the filter, because it is cleared only when the connection state changes. Retry closes the connection shared with the other blotters; it should re-subscribe only this one. (Blotter filter review 2026-12-25)

## Log

- 2026-12-25 created
- 2026-12-27 08:59 — set modules = oms-ui, oms-streaming-service, oms-knowledge-base
- 2026-12-27 08:59 — proposal gate passed; awaiting human approval
- 2026-12-27 09:37 — proposal approved by Toni Badertscher
- 2026-12-27 09:37 — proposal → design
- 2026-12-27 14:17 — design gate passed; awaiting human approval
- 2026-12-27 14:23 — design approved by Toni Badertscher
- 2026-12-27 14:23 — design → plan
- 2026-12-27 16:32 — plan → implement
- 2026-12-27 16:36 — implement → verify
- 2026-12-27 16:50 — verify run: pass
- 2026-12-27 16:51 — verify → done
- 2026-12-27 17:15 — archived
