---
id: SPEC-0151
title: Give simulator accepts a stable command id
type: fix
status: done
awaiting:
autopilot: false
modules: [oms-exchange-simulator, oms-knowledge-base]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-17
blocked_from:
blocked_reason:
---

# SPEC-0151 — Give simulator accepts a stable command id

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

oms-exchange-simulator sends OrderAcceptCmd with a commandId derived from the order event it answers (as it already does for reject, cancel, cancel reject and replace), not a fresh UUID. A replayed oms_orders record then yields an accept that oms-core recognises as a repeat and acknowledges, where since SPEC-0135 a second accept under a new commandId is refused by the order's state, dead-lettered and raises oms-dead-letters. Check the fill's commandId the same way (its execId is already stable). Found by the independent review of SPEC-0135, 2026-12-17.

## Log

- 2026-12-17 created
- 2026-12-19 14:11 — proposal gate passed; awaiting human approval
- 2026-12-19 14:22 — proposal approved by Toni Badertscher
- 2026-12-19 14:22 — proposal → design
- 2026-12-19 14:31 — design gate passed; awaiting human approval
- 2026-12-19 14:35 — design approved by Toni Badertscher
- 2026-12-19 14:35 — design → plan
- 2026-12-19 14:48 — plan → implement
- 2026-12-26 09:19 — verify run: pass
- 2026-12-26 09:19 — implement → verify
- 2026-12-26 09:19 — verify → done
- 2026-12-26 09:31 — archived
