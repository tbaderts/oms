---
id: SPEC-0117
title: Overhaul OMS documentation and remove legacy content
type: chore
status: done
awaiting:
autopilot: false
modules: [oms-knowledge-base, oms-core, oms-streaming-service, oms-exchange-simulator, oms-price-service, oms-ui, oms-contracts, oms-kafka-errors, mission-control]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-11
blocked_from:
blocked_reason:
---

# SPEC-0117 — Overhaul OMS documentation and remove legacy content

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

oms documentation: I would like to improve oms documentation in a number of areas:
- oms/README.md: this is what people see on github and it needs a professional look with nice vector graphics
- service modules: (oms-core, oms-price-service, oms-exchange-simulator etc.) improve moule documentation, describing architecture, purpose and core features. also include nice vector graphics
- oms\oms-knowledge-base: remove deprecated content, review what's there, fill the gaps and make sure there isn't any outdated stuff dangling around
- remove/clean-up legacy across oms: oms\docs (content here still needed). delete/remove outdated info everywhere

## Log

- 2026-12-11 created
- 2026-12-11 07:25 — autopilot on
- 2026-12-11 07:27 — set modules = oms-knowledge-base, oms-core, oms-streaming-service, oms-exchange-simulator, oms-price-service, oms-ui, oms-contracts, oms-kafka-errors, mission-control
- 2026-12-11 07:27 — proposal gate passed; awaiting human approval
- 2026-12-11 07:32 — proposal approved by Toni Badertscher
- 2026-12-11 07:32 — proposal → design
- 2026-12-11 07:35 — design → plan
- 2026-12-11 07:35 — blocked: Design ready for human review (design.md) before planning. Unblock to continue, or add a note with changes.
- 2026-12-11 07:35 — unblocked → plan
- 2026-12-11 07:36 — plan → implement
- 2026-12-11 08:16 — autopilot switched off: no progress after 2 continuation prompts at stage implement
- 2026-12-11 08:31 — verify run: pass
- 2026-12-11 08:31 — implement → verify
- 2026-12-11 08:32 — verify run: pass
- 2026-12-11 08:35 — verify run: pass
- 2026-12-11 08:35 — verify → done
- 2026-12-11 08:35 — autopilot off
- 2026-12-25 08:56 — archived
