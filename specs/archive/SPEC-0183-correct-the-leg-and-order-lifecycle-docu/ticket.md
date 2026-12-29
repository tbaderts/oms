---
id: SPEC-0183
title: Correct the leg and order lifecycle documentation
type: chore
status: done
awaiting:
autopilot: false
modules: [oms-core, oms-knowledge-base]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-28
blocked_from:
blocked_reason:
---

# SPEC-0183 — Correct the leg and order lifecycle documentation

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Close TD-10 and TD-6 of the technical debt register. TD-10: leg is set on client and market orders and tagged on the SLA timers, but the register, the Order SLA Monitoring page and the comment in OrderSlaRecorder still say it is not populated; check this against the code and correct them. TD-6: the Order Lifecycle page says the code wins, but its diagram and sections still show transitions the state machine refuses (NEW to REJ, NEW to CXL, UNACK to CXL, UNACK to FILLED); rewrite them to match the code. No change in behaviour.

## Log

- 2026-12-28 created
- 2026-12-28 19:08 — autopilot on (session bf5c0169)
- 2026-12-28 19:09 — proposal gate passed; awaiting human approval
- 2026-12-28 19:09 — proposal approved by Toni Badertscher
- 2026-12-28 19:09 — proposal → design
- 2026-12-28 19:10 — design gate passed; awaiting human approval
- 2026-12-28 19:10 — design approved by Toni Badertscher
- 2026-12-28 19:10 — design → plan
- 2026-12-28 19:10 — plan → implement
- 2026-12-28 19:14 — implement → verify
- 2026-12-28 19:53 — verify run: fail
- 2026-12-28 20:31 — verify run: pass
- 2026-12-28 20:40 — verify → done
- 2026-12-28 20:40 — autopilot off
- 2026-12-28 22:42 — archived
