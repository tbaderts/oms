---
id: SPEC-0182
title: Sync tradable instruments with the price service
type: feature
status: done
awaiting:
autopilot: false
modules: [oms-contracts, oms-price-service, oms-core, oms-knowledge-base]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-28
blocked_from:
blocked_reason:
---

# SPEC-0182 — Sync tradable instruments with the price service

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Close TD-18 of the technical debt register. The tradable instruments of oms-core are a one-time snapshot of the price service's US listing and are not synchronised with its daily-refreshed InstrumentCatalog. Keep them in step with a scheduled or event-driven sync that adds newly listed instruments and deactivates delisted ones, so that traders can trade newly listed symbols and orders for delisted symbols are refused by the OMS instead of failing at the venue.

## Log

- 2026-12-28 created
- 2026-12-28 22:39 — autopilot on (session bf5c0169)
- 2026-12-28 22:41 — set modules = oms-contracts, oms-price-service, oms-core, oms-knowledge-base
- 2026-12-28 22:41 — proposal gate passed; awaiting human approval
- 2026-12-28 22:41 — proposal approved by Toni Badertscher
- 2026-12-28 22:41 — proposal → design
- 2026-12-28 22:44 — design gate passed; awaiting human approval
- 2026-12-28 22:45 — design approved by Toni Badertscher
- 2026-12-28 22:45 — design → plan
- 2026-12-28 22:45 — plan → implement
- 2026-12-28 23:15 — reopened at proposal: AC-11 asks for TD-18 under the resolved entries; SPEC-0184 (approved) removes that section from the register
- 2026-12-28 23:15 — proposal gate passed; awaiting human approval
- 2026-12-29 07:34 — proposal approved by Toni Badertscher
- 2026-12-29 07:34 — proposal → design
- 2026-12-29 07:34 — design gate passed; awaiting human approval
- 2026-12-29 07:36 — design approved by Toni Badertscher
- 2026-12-29 07:36 — design → plan
- 2026-12-29 07:36 — plan → implement
- 2026-12-29 07:40 — implement → verify
- 2026-12-29 07:54 — autopilot switched off: no progress after 2 continuation prompts at stage verify
- 2026-12-29 07:57 — reopened at proposal: Reviews found 11 issues: old listings are applied, hand-added rows lose their protection, rollback and second upgrade break the replica and leave instruments inactive; needs a maximum listing age and new criteria
- 2026-12-29 07:58 — proposal gate passed; awaiting human approval
- 2026-12-29 07:58 — autopilot on (session bf5c0169)
- 2026-12-29 07:59 — proposal approved by Toni Badertscher
- 2026-12-29 07:59 — proposal → design
- 2026-12-29 07:59 — design gate passed; awaiting human approval
- 2026-12-29 08:01 — design approved by Toni Badertscher
- 2026-12-29 08:01 — design → plan
- 2026-12-29 08:01 — plan → implement
- 2026-12-29 08:28 — implement → verify
- 2026-12-29 10:22 — verify run: pass
- 2026-12-29 10:22 — verify → done
- 2026-12-29 10:22 — autopilot off
- 2026-12-29 10:32 — archived
